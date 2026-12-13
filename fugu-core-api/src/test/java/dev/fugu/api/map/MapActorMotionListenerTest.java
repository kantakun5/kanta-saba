package dev.fugu.api.map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.fugu.api.map.MapActorMotionListener.ActorMotionEvent;
import dev.fugu.api.map.MapActorMotionListener.ActorMotionOp;
import dev.fugu.api.map.MapActorMotionListener.MotionTargetPoint;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class MapActorMotionListenerTest {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000031");

    private static MotionTargetPoint point(float v) {
        return new MotionTargetPoint(v, v, v);
    }

    @Test
    void opEnumShape() {
        assertEquals(3, ActorMotionOp.values().length);
        assertEquals(ActorMotionOp.PLAY, ActorMotionOp.valueOf("PLAY"));
        assertEquals(ActorMotionOp.STOP, ActorMotionOp.valueOf("STOP"));
        assertEquals(ActorMotionOp.HITSTOP, ActorMotionOp.valueOf("HITSTOP"));
        assertEquals(6, ActorMotionEvent.MAX_TARGETS);
    }

    @Test
    void motionTargetPointRequiresFiniteCoordinates() {
        MotionTargetPoint ok = new MotionTargetPoint(0f, -1.5f, 3.25f);
        assertEquals(-1.5f, ok.y());
        assertThrows(
                IllegalArgumentException.class, () -> new MotionTargetPoint(Float.NaN, 0, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MotionTargetPoint(0, Float.POSITIVE_INFINITY, 0));
        assertThrows(
                IllegalArgumentException.class,
                () -> new MotionTargetPoint(0, 0, Float.NEGATIVE_INFINITY));
    }

    @Test
    void actorMotionEventCopiesTargetsAndEnforcesMaxSix() {
        List<MotionTargetPoint> targets = new ArrayList<>();
        for (int i = 0; i < ActorMotionEvent.MAX_TARGETS; i++) {
            targets.add(point(i));
        }
        ActorMotionEvent event =
                new ActorMotionEvent(
                        ACTOR, ActorMotionOp.PLAY, "motion-1", 1.0f, 0, targets, 123L);
        targets.clear();

        assertEquals(ActorMotionEvent.MAX_TARGETS, event.targets().size());
        assertEquals(ActorMotionOp.PLAY, event.op());
        assertThrows(
                UnsupportedOperationException.class, () -> event.targets().add(point(9)));

        List<MotionTargetPoint> seven = new ArrayList<>(event.targets());
        seven.add(point(7));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.PLAY, "m", 1.0f, 0, seven, 0L));
    }

    @Test
    void actorMotionEventValidatesRangesAndNulls() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.PLAY, "m", Float.NaN, 0, List.of(), 0L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.PLAY, "m", Float.POSITIVE_INFINITY, 0, List.of(), 0L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.PLAY, "m", -0.1f, 0, List.of(), 0L));
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.HITSTOP, "m", 0f, -1, List.of(), 0L));
        // Zero speed / zero hitstop frames are the allowed lower boundaries.
        ActorMotionEvent boundary =
                new ActorMotionEvent(ACTOR, ActorMotionOp.STOP, "m", 0f, 0, List.of(), 0L);
        assertEquals(0, boundary.targets().size());

        assertThrows(
                NullPointerException.class,
                () -> new ActorMotionEvent(null, ActorMotionOp.PLAY, "m", 1f, 0, List.of(), 0L));
        assertThrows(
                NullPointerException.class,
                () -> new ActorMotionEvent(ACTOR, null, "m", 1f, 0, List.of(), 0L));
        assertThrows(
                NullPointerException.class,
                () -> new ActorMotionEvent(ACTOR, ActorMotionOp.PLAY, null, 1f, 0, List.of(), 0L));
        assertThrows(
                NullPointerException.class,
                () -> new ActorMotionEvent(ACTOR, ActorMotionOp.PLAY, "m", 1f, 0, null, 0L));
        assertThrows(
                NullPointerException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR,
                                ActorMotionOp.PLAY,
                                "m",
                                1f,
                                0,
                                Arrays.asList(point(1), null),
                                0L));
    }

    @Test
    void serverTimeMsMustBeNonNegative() {
        assertThrows(
                IllegalArgumentException.class,
                () ->
                        new ActorMotionEvent(
                                ACTOR, ActorMotionOp.PLAY, "m", 1f, 0, List.of(), -1L));
        // 0 is the allowed lower boundary.
        ActorMotionEvent boundary =
                new ActorMotionEvent(ACTOR, ActorMotionOp.PLAY, "m", 1f, 0, List.of(), 0L);
        assertEquals(0L, boundary.serverTimeMs());
    }

    @Test
    void listenerLambdaReceivesEvent() {
        AtomicReference<ActorMotionEvent> seen = new AtomicReference<>();
        MapActorMotionListener listener = seen::set;
        ActorMotionEvent event =
                new ActorMotionEvent(
                        ACTOR,
                        ActorMotionOp.HITSTOP,
                        "m",
                        2.0f,
                        3,
                        List.of(point(1)),
                        999L);
        listener.onActorMotion(event);
        assertEquals(event, seen.get());
        assertEquals(3, seen.get().hitstopFrames());
    }
}
