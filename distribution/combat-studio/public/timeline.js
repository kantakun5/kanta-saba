import { BONE_NAMES, TRACK_DEFS, clamp } from "/motion-eval.js";

export class CombatTimelineUI {
  constructor(dom, callbacks) {
    this.dom = dom;
    this.cb = callbacks;
    this.motion = null;
    this.currentFrame = 0;
    this.selected = null;
    this.loopA = 0;
    this.loopB = null;
    this.loopEnabled = false;
    this.muted = new Set();
    this.solo = new Set();
    this._draggingRuler = false;

    this._buildHeaders();
    this._bindRulerDrag();
  }

  getTrackVisibility() {
    const hasSolo = this.solo.size > 0;
    const vis = {};
    for (const tr of TRACK_DEFS) {
      if (hasSolo) {
        vis[tr.key] = this.solo.has(tr.key) && !this.muted.has(tr.key);
      } else {
        vis[tr.key] = !this.muted.has(tr.key);
      }
    }
    return vis;
  }

  _buildHeaders() {
    this.dom.trackHeaders.innerHTML = "";
    this.headerButtons = {};
    for (const tr of TRACK_DEFS) {
      const row = document.createElement("div");
      row.className = "track-header-row";
      row.dataset.track = tr.key;
      row.title = `${tr.label} (${tr.key})`;

      const label = document.createElement("span");
      label.className = "track-label";
      label.textContent = tr.label;
      label.title = `${tr.label} (${tr.key})`;
      label.style.borderLeft = `3px solid ${tr.color}`;
      label.style.paddingLeft = "6px";

      const ms = document.createElement("div");
      ms.className = "track-ms";

      const muteBtn = document.createElement("button");
      muteBtn.type = "button";
      muteBtn.className = "ms-btn mute";
      muteBtn.textContent = "M";
      muteBtn.title = `${tr.label} ミュート`;
      muteBtn.dataset.track = tr.key;
      muteBtn.dataset.action = "mute";
      muteBtn.setAttribute("aria-pressed", "false");
      muteBtn.addEventListener("click", () => this.toggleMute(tr.key));

      const soloBtn = document.createElement("button");
      soloBtn.type = "button";
      soloBtn.className = "ms-btn solo";
      soloBtn.textContent = "S";
      soloBtn.title = `${tr.label} ソロ`;
      soloBtn.dataset.track = tr.key;
      soloBtn.dataset.action = "solo";
      soloBtn.setAttribute("aria-pressed", "false");
      soloBtn.addEventListener("click", () => this.toggleSolo(tr.key));

      ms.append(muteBtn, soloBtn);
      row.append(label, ms);
      this.dom.trackHeaders.appendChild(row);
      this.headerButtons[tr.key] = { muteBtn, soloBtn };
    }
  }

  toggleMute(trackKey) {
    if (this.muted.has(trackKey)) this.muted.delete(trackKey);
    else this.muted.add(trackKey);
    this._syncHeaderStates();
    this.renderLanes();
    this.cb.onVisibilityChange(this.getTrackVisibility());
  }

  toggleSolo(trackKey) {
    if (this.solo.has(trackKey)) this.solo.delete(trackKey);
    else this.solo.add(trackKey);
    this._syncHeaderStates();
    this.renderLanes();
    this.cb.onVisibilityChange(this.getTrackVisibility());
  }

  _syncHeaderStates() {
    for (const tr of TRACK_DEFS) {
      const { muteBtn, soloBtn } = this.headerButtons[tr.key];
      const m = this.muted.has(tr.key);
      const s = this.solo.has(tr.key);
      muteBtn.classList.toggle("active", m);
      muteBtn.setAttribute("aria-pressed", String(m));
      soloBtn.classList.toggle("active", s);
      soloBtn.setAttribute("aria-pressed", String(s));
    }
  }

  _bindRulerDrag() {
    const frameFromClientX = (clientX) => {
      if (!this.motion) return 0;
      const rect = (this.dom.rulerTicks || this.dom.frameRuler).getBoundingClientRect();
      const ratio = clamp((clientX - rect.left) / Math.max(1, rect.width), 0, 1);
      return Math.round(ratio * this.motion.totalFrames);
    };

    this.dom.frameRuler.addEventListener("pointerdown", (e) => {
      this._draggingRuler = true;
      this.dom.frameRuler.setPointerCapture(e.pointerId);
      this.cb.onScrubFrame(frameFromClientX(e.clientX));
    });
    this.dom.frameRuler.addEventListener("pointermove", (e) => {
      if (!this._draggingRuler) return;
      this.cb.onScrubFrame(frameFromClientX(e.clientX));
    });
    const endDrag = () => {
      this._draggingRuler = false;
    };
    this.dom.frameRuler.addEventListener("pointerup", endDrag);
    this.dom.frameRuler.addEventListener("pointercancel", endDrag);
  }

  setMotion(motion) {
    this.motion = motion;
    this.loopA = 0;
    this.loopB = motion ? motion.totalFrames : 0;
    this.renderRuler();
    this.renderLanes();
    this.setPlayhead(this.currentFrame);
    this.updateAbBracket();
  }

  setSelected(sel) {
    this.selected = sel;
    this.renderLanes();
  }

  setAbLoop(a, b, enabled) {
    this.loopA = a;
    this.loopB = b;
    this.loopEnabled = enabled;
    this.updateAbBracket();
  }

  updateAbBracket() {
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const a = clamp(this.loopA ?? 0, 0, total);
    const b = clamp(this.loopB ?? total, 0, total);
    const lo = Math.min(a, b);
    const hi = Math.max(a, b);

    this.dom.abRangeText.textContent = `A:${lo}F / B:${hi}F`;
    if (this.loopEnabled || (lo > 0 || hi < total)) {
      this.dom.abBracket.classList.remove("hidden");
      this.dom.abBracket.style.left = `${(lo / total) * 100}%`;
      this.dom.abBracket.style.width = `${Math.max(1, ((hi - lo) / total) * 100)}%`;
      this.dom.abBracket.style.opacity = this.loopEnabled ? "1" : "0.45";
    } else {
      this.dom.abBracket.classList.add("hidden");
    }
  }

  setPlayhead(frame) {
    this.currentFrame = frame;
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const pct = clamp(frame / total, 0, 1) * 100;
    this.dom.playhead.style.left = `${pct}%`;
  }

  renderRuler() {
    if (!this.motion) return;
    this.dom.rulerTicks.innerHTML = "";
    const total = Math.max(1, this.motion.totalFrames);
    const step = total <= 30 ? 2 : 5;
    const majorEvery = total <= 30 ? 10 : 10;
    for (let f = 0; f <= total; f += 1) {
      if (f % step !== 0 && f !== total) continue;
      const pct = (f / total) * 100;
      const tick = document.createElement("div");
      const isMajor = f % majorEvery === 0 || f === total;
      tick.className = `ruler-tick${isMajor ? " major" : ""}`;
      tick.style.left = `${pct}%`;
      this.dom.rulerTicks.appendChild(tick);

      if (isMajor) {
        const lbl = document.createElement("span");
        lbl.className = "ruler-label";
        lbl.style.left = `${pct}%`;
        lbl.textContent = `${f}`;
        this.dom.rulerTicks.appendChild(lbl);
      }
    }
  }

  renderLanes() {
    if (!this.motion) return;
    const total = Math.max(1, this.motion.totalFrames);
    const vis = this.getTrackVisibility();
    this.dom.trackLanes.innerHTML = "";

    for (const tr of TRACK_DEFS) {
      const lane = document.createElement("div");
      lane.className = `track-lane${vis[tr.key] ? "" : " dimmed"}`;
      lane.dataset.track = tr.key;

      const laneInner = document.createElement("div");
      laneInner.className = "track-lane-inner";
      lane.appendChild(laneInner);

      if (tr.key === "bones") {
        const frameMap = new Map();
        for (const bone of BONE_NAMES) {
          const kfs = this.motion.bones?.[bone] || [];
          for (let idx = 0; idx < kfs.length; idx += 1) {
            const f = Number(kfs[idx].frame);
            if (!frameMap.has(f)) frameMap.set(f, { bone, index: idx });
          }
        }
        for (const [f, info] of frameMap.entries()) {
          const d = document.createElement("div");
          const isSel = this.selected?.track === "bones" && Number(this.selected?.frame) === f;
          d.className = `track-diamond${isSel ? " selected" : ""}`;
          d.style.left = `${clamp(f / total, 0, 1) * 100}%`;
          d.style.background = (this.motion.keyFrames || []).includes(f) ? "#facc15" : tr.color;
          d.title = `骨格キーフレーム ${f}F (${info.bone})`;
          d.dataset.track = "bones";
          d.dataset.frame = String(f);
          d.addEventListener("click", (e) => {
            e.stopPropagation();
            this.cb.onSelectEvent({
              track: "bones",
              id: info.bone,
              bone: info.bone,
              index: info.index,
              frame: f,
            });
          });
          laneInner.appendChild(d);
        }
      } else if (tr.key === "sounds") {
        const list = this.motion.sounds || [];
        list.forEach((se, idx) => {
          const f = Number(se.frame) || 0;
          const d = document.createElement("div");
          const isSel = this.selected?.track === "sounds" && this.selected?.index === idx;
          d.className = `track-diamond${isSel ? " selected" : ""}`;
          d.style.left = `${clamp(f / total, 0, 1) * 100}%`;
          d.style.background = tr.color;
          d.title = `${se.id} (${f}F): ${se.sound}`;
          d.dataset.track = "sounds";
          d.dataset.id = se.id;
          d.dataset.index = String(idx);
          d.addEventListener("click", (e) => {
            e.stopPropagation();
            this.cb.onSelectEvent({
              track: "sounds",
              id: se.id,
              index: idx,
              frame: f,
            });
          });
          laneInner.appendChild(d);
        });
      } else {
        const list = this.motion[tr.key] || [];
        const entries = list.map((item, idx) => {
          const sf = clamp(Number(item.startFrame) || 0, 0, total);
          const ef = clamp(Number(item.endFrame) || sf, sf, total);
          return { item, idx, sf, ef, subLane: 0 };
        });
        const sorted = [...entries].sort((a, b) => (a.sf - b.sf) || (a.ef - b.ef) || (a.idx - b.idx));
        const laneEnds = [];
        for (const entry of sorted) {
          let assigned = -1;
          for (let l = 0; l < laneEnds.length; l += 1) {
            if (laneEnds[l] < entry.sf) {
              assigned = l;
              laneEnds[l] = entry.ef;
              break;
            }
          }
          if (assigned === -1) {
            assigned = laneEnds.length;
            laneEnds.push(entry.ef);
          }
          entry.subLane = assigned;
        }
        const useSubLanes = laneEnds.length >= 2;

        for (const entry of entries) {
          const { item, idx, sf, ef, subLane } = entry;
          const leftPct = (sf / total) * 100;
          const widthPct = Math.max(2.2, ((ef - sf) / total) * 100);

          const bar = document.createElement("div");
          const isSel = this.selected?.track === tr.key && this.selected?.index === idx;
          const subClass = useSubLanes ? (subLane % 2 === 0 ? " sub-top" : " sub-bot") : "";
          bar.className = `track-bar${subClass}${isSel ? " selected" : ""}`;
          bar.style.left = `${leftPct}%`;
          bar.style.width = `${widthPct}%`;
          bar.style.background = item.color || item.accentColor || tr.color;
          bar.textContent = item.id || `${tr.key}_${idx}`;
          bar.title = `${item.id} (${sf}F〜${ef}F)`;
          bar.dataset.track = tr.key;
          bar.dataset.id = item.id || `${tr.key}_${idx}`;
          bar.dataset.index = String(idx);
          bar.addEventListener("click", (e) => {
            e.stopPropagation();
            this.cb.onSelectEvent({
              track: tr.key,
              id: item.id || `${tr.key}_${idx}`,
              index: idx,
              startFrame: sf,
              endFrame: ef,
            });
          });
          laneInner.appendChild(bar);
        }
      }

      this.dom.trackLanes.appendChild(lane);
    }
  }
}
