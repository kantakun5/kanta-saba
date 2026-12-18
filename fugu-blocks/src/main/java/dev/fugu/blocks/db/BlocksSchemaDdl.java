package dev.fugu.blocks.db;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Frozen B-233b DDL v1 (design 2.2): 24 tables, 32 named indexes
 * (22 ordinary + 10 unique), 2 BEFORE UPDATE transition triggers on
 * {@code world_texture_assets}. The DDL text below is the design-book
 * canonical text applied verbatim; do not "improve" constraints here --
 * any change here changes the frozen schema contract.
 */
public final class BlocksSchemaDdl {
    private BlocksSchemaDdl() {}

    public static final int EXPECTED_TABLE_COUNT = 24;
    public static final int EXPECTED_INDEX_COUNT = 32;
    public static final int EXPECTED_UNIQUE_INDEX_COUNT = 10;
    public static final int EXPECTED_NORMAL_INDEX_COUNT = 22;
    public static final int EXPECTED_TRIGGER_COUNT = 2;
    public static final int SCHEMA_VERSION = 1;

    /**
     * Expected {@code schema_meta.schema_sha256}: SHA-256 (lowercase hex) of the
     * frozen {@link #DDL} text encoded UTF-8, computed from the frozen DDL at
     * B-233b Fix-1. Any DDL change must recompute this constant deliberately;
     * startup Step 0 requires exact equality (format alone is not sufficient).
     */
    public static final String EXPECTED_SCHEMA_SHA256 =
            "f4b41fd64e14cf327d2185cb59cb11adb75d7895d07892d884c3a974117bc799";

    /** Recomputes SHA-256 of the frozen DDL text; must always equal {@link #EXPECTED_SCHEMA_SHA256}. */
    public static String computeExpectedSchemaSha256() {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(DDL.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(64);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    /** Verbatim frozen DDL (design 2.2). */
    public static final String DDL = """
-- 1. スキーマ版メタ
CREATE TABLE schema_meta (
    id            INTEGER PRIMARY KEY CHECK(id = 1),
    version       INTEGER NOT NULL CHECK(version = 1),
    schema_sha256 TEXT NOT NULL CHECK(length(schema_sha256) = 64),
    applied_at    INTEGER NOT NULL
);

-- 2. 本人別永続保存世代・確定下限台帳（W0-01/R01: next_alloc_gen と min_committed_gen を分離、通常保存で変わる .dat 全体 SHA ではなくカスタム追跡状態ダイジェストを保持）
CREATE TABLE player_asset_generations (
    actor_uuid                 TEXT PRIMARY KEY NOT NULL,
    next_alloc_gen             INTEGER NOT NULL CHECK(next_alloc_gen >= 1),
    min_committed_gen          INTEGER NOT NULL CHECK(min_committed_gen >= 0),
    last_committed_ref_id      TEXT,
    last_committed_fingerprint TEXT CHECK(last_committed_fingerprint IS NULL OR length(last_committed_fingerprint) = 64),
    last_op_kind               TEXT CHECK(last_op_kind IS NULL OR last_op_kind IN ('PLACE','DEBIT','GRANT')),
    last_tracked_state_digest  TEXT CHECK(last_tracked_state_digest IS NULL OR length(last_tracked_state_digest) = 64),
    updated_epoch_ms           INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    CHECK(next_alloc_gen > min_committed_gen),
    CHECK(
        (min_committed_gen = 0 AND last_committed_ref_id IS NULL AND last_committed_fingerprint IS NULL AND last_op_kind IS NULL AND last_tracked_state_digest IS NULL)
        OR (min_committed_gen >= 1 AND last_committed_ref_id IS NOT NULL AND last_committed_fingerprint IS NOT NULL AND last_op_kind IS NOT NULL AND last_tracked_state_digest IS NOT NULL)
    )
);

-- 3. 試行ごとの保存世代予約・不変指紋・系譜台帳（R01: 初回/欠番後の確定前は prev_committed_gen=0 かつ GENESIS_LINEAGE_FINGERPRINT(actor_uuid)、SUBMITTED 遷移は試行本体と同一 TX）
CREATE TABLE player_asset_gen_reservations (
    actor_uuid                TEXT NOT NULL REFERENCES player_asset_generations(actor_uuid),
    reserved_gen              INTEGER NOT NULL CHECK(reserved_gen >= 1),
    op_kind                   TEXT NOT NULL CHECK(op_kind IN ('PLACE','DEBIT','GRANT')),
    attempt_ref_id            TEXT NOT NULL UNIQUE,
    save_nonce                TEXT NOT NULL UNIQUE,
    prev_committed_gen        INTEGER NOT NULL CHECK(prev_committed_gen >= 0),
    prev_lineage_fingerprint  TEXT NOT NULL CHECK(length(prev_lineage_fingerprint) = 64),
    lineage_fingerprint       TEXT NOT NULL UNIQUE CHECK(length(lineage_fingerprint) = 64),
    reservation_state         TEXT NOT NULL CHECK(reservation_state IN ('RESERVED','SUBMITTED','COMMITTED','NO_EFFECT','UNKNOWN')),
    created_epoch_ms          INTEGER NOT NULL CHECK(created_epoch_ms >= 0),
    updated_epoch_ms          INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    PRIMARY KEY (actor_uuid, reserved_gen),
    CHECK(reserved_gen > prev_committed_gen)
);
CREATE INDEX idx_gen_res_actor_state ON player_asset_gen_reservations(actor_uuid, reservation_state);

-- 4. Gateway world 画像物理容量＆実ファイル観測世代台帳（W0-01a/V5-05: 注文解放と物理容量解放を分離、行内 CHECK に加え BEFORE UPDATE トリガ＋単一 writer CAS で ever_put_submitted 不逆性および確定済み共有資産の非巻戻しを DB 層で強制）
CREATE TABLE world_texture_assets (
    sha256               TEXT PRIMARY KEY NOT NULL CHECK(length(sha256) = 64),
    bytes                INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 65536),
    asset_status         TEXT NOT NULL CHECK(asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED','PUT_UNKNOWN','RELEASED_UNSENT')),
    ever_put_submitted   INTEGER NOT NULL DEFAULT 0 CHECK(ever_put_submitted IN (0, 1)),
    observed_storage_gen INTEGER NOT NULL DEFAULT 0 CHECK(observed_storage_gen >= 0),
    ref_count            INTEGER NOT NULL CHECK(ref_count >= 0),
    created_epoch_sec    INTEGER NOT NULL,
    CHECK(asset_status <> 'RELEASED_UNSENT' OR (ever_put_submitted = 0 AND ref_count = 0)),
    CHECK(asset_status NOT IN ('PUT_SUBMITTED','UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED','PUT_UNKNOWN') OR ever_put_submitted = 1)
);
CREATE TRIGGER trg_world_texture_ever_put_immutable
BEFORE UPDATE ON world_texture_assets
WHEN OLD.ever_put_submitted = 1 AND NEW.ever_put_submitted <> 1
BEGIN
    SELECT RAISE(ABORT, 'world_texture_assets.ever_put_submitted is irreversible');
END;
CREATE TRIGGER trg_world_texture_no_rewind_confirmed
BEFORE UPDATE ON world_texture_assets
WHEN OLD.asset_status IN ('UPLOADED_REFERENCED','ORPHAN_UNRECLAIMED')
 AND NEW.asset_status IN ('RESERVED_UNSENT','PUT_SUBMITTED','PUT_UNKNOWN','RELEASED_UNSENT')
BEGIN
    SELECT RAISE(ABORT, 'cannot rewind confirmed world_texture_assets');
END;

-- 5. カスタムブロック定義正本（発行後本文不変 content_rev=1、初期 visibility='PRIVATE'、R02a: 石化が要する削除主体種別・削除境界IDを削除同一確定TXで耐久保存し除外監査ログへ非依存）
CREATE TABLE block_defs (
    block_def_id             TEXT PRIMARY KEY NOT NULL,
    creator_uuid             TEXT NOT NULL,
    display_name             TEXT NOT NULL CHECK(length(display_name) > 0),
    resolution_edge          INTEGER NOT NULL CHECK(resolution_edge IN (16, 32, 64)),
    texture_sha256           TEXT NOT NULL REFERENCES world_texture_assets(sha256),
    host_material_key        TEXT NOT NULL,
    base_craft_material_key  TEXT NOT NULL,
    physics_json             TEXT NOT NULL,
    visibility               TEXT NOT NULL CHECK(visibility IN ('PRIVATE', 'PUBLIC')),
    lifecycle_state          TEXT NOT NULL CHECK(lifecycle_state IN ('ACTIVE', 'DELETED_TOMBSTONE')),
    deleted_actor_kind       TEXT CHECK(deleted_actor_kind IS NULL OR deleted_actor_kind IN ('CREATOR', 'ADMIN')),
    deleted_boundary_id      TEXT CHECK(deleted_boundary_id IS NULL OR length(deleted_boundary_id) > 0),
    public_price_minor       INTEGER NOT NULL CHECK(public_price_minor BETWEEN 0 AND 10000000000),
    has_script               INTEGER NOT NULL CHECK(has_script IN (0, 1)),
    revision                 INTEGER NOT NULL CHECK(revision >= 0),
    content_rev              INTEGER NOT NULL CHECK(content_rev = 1),
    created_epoch_sec        INTEGER NOT NULL,
    updated_epoch_sec        INTEGER NOT NULL CHECK(updated_epoch_sec >= created_epoch_sec),
    CHECK(
        (lifecycle_state = 'ACTIVE' AND deleted_actor_kind IS NULL AND deleted_boundary_id IS NULL)
        OR (lifecycle_state = 'DELETED_TOMBSTONE' AND deleted_actor_kind IS NOT NULL AND deleted_boundary_id IS NOT NULL)
    )
);
CREATE INDEX idx_block_defs_public ON block_defs(visibility, lifecycle_state, updated_epoch_sec DESC, block_def_id ASC);
CREATE INDEX idx_block_defs_creator ON block_defs(creator_uuid, lifecycle_state);

-- 6. 定義スクリプト（APR-13: 非空検証済みのみ行作成、APR-19: 7x6x9・物理整合検証済みのみ保存）
CREATE TABLE block_scripts (
    block_def_id       TEXT PRIMARY KEY NOT NULL REFERENCES block_defs(block_def_id),
    script_version     INTEGER NOT NULL CHECK(script_version = 1),
    script_json        TEXT NOT NULL,
    estimated_steps    INTEGER NOT NULL CHECK(estimated_steps BETWEEN 0 AND 256),
    max_chain_depth    INTEGER NOT NULL CHECK(max_chain_depth BETWEEN 0 AND 3),
    has_periodic       INTEGER NOT NULL CHECK(has_periodic IN (0, 1)),
    min_periodic_ticks INTEGER,
    content_rev        INTEGER NOT NULL CHECK(content_rev = 1),
    CHECK((has_periodic = 0 AND min_periodic_ticks IS NULL) OR (has_periodic = 1 AND min_periodic_ticks IS NOT NULL AND min_periodic_ticks >= 10))
);

-- 7. ドラフト正本（同時3件/24h/32版/Undo・Redo含め processing_gen 単調増分）
CREATE TABLE block_drafts (
    draft_id                 TEXT PRIMARY KEY NOT NULL,
    owner_uuid               TEXT NOT NULL,
    display_name             TEXT NOT NULL CHECK(length(display_name) > 0),
    display_rev              INTEGER NOT NULL CHECK(display_rev >= 0),
    processing_gen           INTEGER NOT NULL CHECK(processing_gen >= 0),
    active_request_id        TEXT,
    resolution_edge          INTEGER NOT NULL CHECK(resolution_edge IN (16, 32, 64)),
    physics_json             TEXT NOT NULL,
    current_sha256           TEXT CHECK(current_sha256 IS NULL OR length(current_sha256) = 64),
    current_texture_ast_json TEXT,
    script_json              TEXT,
    status                   TEXT NOT NULL CHECK(status IN ('created','queued','running','ready','failed','cancelled','expired')),
    history_json             TEXT NOT NULL,
    unique_sha_count         INTEGER NOT NULL CHECK(unique_sha_count BETWEEN 0 AND 32),
    created_epoch_sec        INTEGER NOT NULL,
    expires_epoch_sec        INTEGER NOT NULL CHECK(expires_epoch_sec >= created_epoch_sec),
    updated_epoch_sec        INTEGER NOT NULL
);
CREATE INDEX idx_block_drafts_owner ON block_drafts(owner_uuid, expires_epoch_sec);

-- 8. 生成要求台帳（物理削除禁止・同一所有者の全ドラフト横断 WHERE owner_uuid = ? で厳密 6,000 ms レート永続化）
CREATE TABLE generation_requests (
    request_id        TEXT PRIMARY KEY NOT NULL,
    owner_uuid        TEXT NOT NULL,
    draft_id          TEXT NOT NULL REFERENCES block_drafts(draft_id),
    processing_gen    INTEGER NOT NULL CHECK(processing_gen >= 0),
    content_hash      TEXT NOT NULL,
    status            TEXT NOT NULL CHECK(status IN ('SUBMITTED','COMPLETED','REJECTED_STALE','FAILED','CANCELLED')),
    result_sha        TEXT CHECK(result_sha IS NULL OR length(result_sha) = 64),
    accepted_epoch_ms INTEGER NOT NULL CHECK(accepted_epoch_ms >= 0),
    created_epoch_sec INTEGER NOT NULL
);
CREATE INDEX idx_gen_req_draft ON generation_requests(draft_id, processing_gen);
CREATE INDEX idx_gen_owner_ms ON generation_requests(owner_uuid, accepted_epoch_ms DESC);

-- 9. Gateway draft 画像資産台帳（W0-01/V5-05: 容量行・送信試行・実ファイル観測世代分離、全PUT終了証明＆HTTP 200＋実ディスク不在確証限定解放）
CREATE TABLE draft_assets (
    draft_id                  TEXT NOT NULL REFERENCES block_drafts(draft_id),
    sha256                    TEXT NOT NULL CHECK(length(sha256) = 64),
    bytes                     INTEGER NOT NULL CHECK(bytes BETWEEN 1 AND 65536),
    gateway_expires_epoch_sec INTEGER CHECK(gateway_expires_epoch_sec IS NULL OR gateway_expires_epoch_sec >= 0),
    put_gen                   INTEGER NOT NULL DEFAULT 0 CHECK(put_gen >= 0),
    observed_storage_gen      INTEGER NOT NULL DEFAULT 0 CHECK(observed_storage_gen >= 0),
    put_phase                 TEXT NOT NULL DEFAULT 'UNSENT' CHECK(put_phase IN ('UNSENT','SUBMITTED','FINISHED','UNKNOWN')),
    delete_phase              TEXT NOT NULL DEFAULT 'OPEN' CHECK(delete_phase IN ('OPEN','CLOSED','SUBMITTED','PROVED','UNKNOWN')),
    status                    TEXT NOT NULL CHECK(status IN ('RESERVED','STORED','UNKNOWN','ORPHAN','RELEASED')),
    PRIMARY KEY (draft_id, sha256)
);

-- 10. ワールド配置ブロック正本
CREATE TABLE placed_blocks (
    world_uuid          TEXT NOT NULL,
    x                   INTEGER NOT NULL,
    y                   INTEGER NOT NULL CHECK(y BETWEEN -64 AND 319),
    z                   INTEGER NOT NULL,
    world_key           TEXT NOT NULL,
    chunk_x             INTEGER NOT NULL,
    chunk_z             INTEGER NOT NULL,
    placement_id        TEXT NOT NULL UNIQUE,
    placement_gen       INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id        TEXT NOT NULL REFERENCES block_defs(block_def_id),
    def_revision        INTEGER NOT NULL CHECK(def_revision >= 1),
    host_material_key   TEXT NOT NULL,
    expected_block_data TEXT NOT NULL,
    state_index         INTEGER NOT NULL CHECK(state_index BETWEEN 0 AND 255),
    placer_uuid         TEXT,
    cell_state          TEXT NOT NULL CHECK(cell_state IN ('ACTIVE', 'QUARANTINED', 'TOMBSTONE_PENDING')),
    placed_epoch_sec    INTEGER NOT NULL,
    PRIMARY KEY (world_uuid, x, y, z)
);
CREATE INDEX idx_placed_chunk ON placed_blocks(world_uuid, chunk_x, chunk_z);
CREATE INDEX idx_placed_def ON placed_blocks(block_def_id, cell_state);

-- 11. チャンク同期＆ミラー世代メタ
CREATE TABLE chunk_sync_meta (
    world_uuid      TEXT NOT NULL,
    chunk_x         INTEGER NOT NULL,
    chunk_z         INTEGER NOT NULL,
    world_key       TEXT NOT NULL,
    chunk_gen       INTEGER NOT NULL CHECK(chunk_gen >= 0),
    mirror_gen      INTEGER NOT NULL CHECK(mirror_gen >= 0),
    content_version INTEGER NOT NULL CHECK(content_version >= 0),
    PRIMARY KEY (world_uuid, chunk_x, chunk_z)
);

-- 12. 配置・物理操作インテント台帳（W0-01/R01/R02a/R02b/R03/APR-25: 1試行=1 boundary_id、Wave 2 無人ピストンは MOVABLE 移動 PISTON_MOVE 限定、終端証拠固定スキーマ evidence_json 強制）
CREATE TABLE placed_block_intents (
    intent_id           TEXT PRIMARY KEY NOT NULL,
    boundary_id         TEXT NOT NULL UNIQUE,
    world_uuid          TEXT NOT NULL,
    chunk_x             INTEGER NOT NULL,
    chunk_z             INTEGER NOT NULL,
    actor_uuid          TEXT,
    expected_asset_gen  INTEGER,
    lineage_fingerprint TEXT CHECK(lineage_fingerprint IS NULL OR length(lineage_fingerprint) = 64),
    live_state_ver      TEXT CHECK(live_state_ver IS NULL OR length(live_state_ver) = 64),
    piston_exec_gen     INTEGER,
    piston_origin_json  TEXT,
    op_kind             TEXT NOT NULL CHECK(op_kind IN ('PLACE','BREAK','PISTON_MOVE','TOMBSTONE_STONE','PULSE_START','PULSE_EXTEND','PULSE_RESTORE')),
    payload_json        TEXT NOT NULL,
    evidence_json       TEXT,
    intent_state        TEXT NOT NULL CHECK(intent_state IN ('RESERVED','WORLD_OBSERVED','MIRROR_PENDING','COMMITTED','ABORTED','UNKNOWN')),
    created_epoch_sec   INTEGER NOT NULL,
    FOREIGN KEY (actor_uuid, expected_asset_gen) REFERENCES player_asset_gen_reservations(actor_uuid, reserved_gen),
    CHECK(op_kind <> 'PLACE' OR (actor_uuid IS NOT NULL AND expected_asset_gen IS NOT NULL AND lineage_fingerprint IS NOT NULL AND live_state_ver IS NOT NULL AND piston_exec_gen IS NULL AND piston_origin_json IS NULL)),
    CHECK(op_kind <> 'PISTON_MOVE' OR (actor_uuid IS NULL AND expected_asset_gen IS NULL AND lineage_fingerprint IS NULL AND piston_exec_gen IS NOT NULL AND piston_exec_gen >= 1 AND piston_origin_json IS NOT NULL)),
    CHECK(op_kind NOT IN ('TOMBSTONE_STONE','PULSE_START','PULSE_EXTEND','PULSE_RESTORE') OR (actor_uuid IS NULL AND expected_asset_gen IS NULL AND lineage_fingerprint IS NULL AND piston_exec_gen IS NULL AND piston_origin_json IS NULL)),
    CHECK(intent_state NOT IN ('COMMITTED','ABORTED') OR (evidence_json IS NOT NULL AND length(evidence_json) > 2))
);
CREATE INDEX idx_intents_active ON placed_block_intents(intent_state, world_uuid, chunk_x, chunk_z);
CREATE INDEX idx_intents_actor ON placed_block_intents(actor_uuid, intent_state) WHERE actor_uuid IS NOT NULL;
CREATE UNIQUE INDEX uq_place_active_actor ON placed_block_intents(actor_uuid)
WHERE op_kind = 'PLACE' AND intent_state NOT IN ('COMMITTED','ABORTED');

-- 13. インテント参加セル逆引き（複数チャンク・ピストン・削除排他用）
CREATE TABLE intent_cells (
    intent_id     TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    world_uuid    TEXT NOT NULL,
    x             INTEGER NOT NULL,
    y             INTEGER NOT NULL,
    z             INTEGER NOT NULL,
    block_def_id  TEXT,
    expected_json TEXT NOT NULL,
    observed_json TEXT,
    PRIMARY KEY (intent_id, world_uuid, x, y, z)
);
CREATE INDEX idx_intent_cell_location ON intent_cells(world_uuid, x, z, y, intent_id);
CREATE INDEX idx_intent_cell_def ON intent_cells(block_def_id, intent_id) WHERE block_def_id IS NOT NULL;

-- 14. セル排他予約
CREATE TABLE cell_reservations (
    world_uuid TEXT NOT NULL,
    x          INTEGER NOT NULL,
    y          INTEGER NOT NULL,
    z          INTEGER NOT NULL,
    intent_id  TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    PRIMARY KEY (world_uuid, x, y, z)
);

-- 15. 破壊現物ドロップ決定台帳（R03/APR-25: SKIP は物理境界 1 の完全終端であり drop_boundary_id IS NULL を強制、境界 2 へ進めない）
CREATE TABLE drop_ledger (
    intent_id        TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    drop_boundary_id TEXT UNIQUE,
    placement_id     TEXT NOT NULL,
    placement_gen    INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id     TEXT NOT NULL REFERENCES block_defs(block_def_id),
    payload_json     TEXT NOT NULL,
    status           TEXT NOT NULL CHECK(status IN ('SKIP','PENDING','SUBMITTED','OBSERVED','UNKNOWN')),
    PRIMARY KEY (placement_id, placement_gen),
    CHECK(status NOT IN ('SKIP','PENDING') OR drop_boundary_id IS NULL),
    CHECK(status NOT IN ('SUBMITTED','OBSERVED') OR drop_boundary_id IS NOT NULL)
);
CREATE INDEX idx_drop_ledger_nonterminal ON drop_ledger(status) WHERE status IN ('PENDING','SUBMITTED','UNKNOWN');
CREATE INDEX idx_drop_ledger_def ON drop_ledger(block_def_id, status);

-- 16. ON_BREAK 独立発火境界＆凍結破壊証拠台帳（W0-01/R03/R04: 8状態・事前非適格 NOT_ELIGIBLE_PRE_BOUNDARY と境界取得後拒否 DENIED_POST_BOUNDARY を分離、照合専用入口 ABORTED_NO_REPLAY_PRE_EXEC・部分作用/不明非再生 UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY、全 CHECK NULL 罠排除）
CREATE TABLE break_script_audit (
    intent_id            TEXT NOT NULL REFERENCES placed_block_intents(intent_id),
    script_boundary_id   TEXT UNIQUE,
    placement_id         TEXT NOT NULL,
    placement_gen        INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id         TEXT NOT NULL REFERENCES block_defs(block_def_id),
    prev_def_revision    INTEGER NOT NULL CHECK(prev_def_revision >= 1),
    prev_cell_state      TEXT NOT NULL CHECK(prev_cell_state = 'ACTIVE'),
    old_world_uuid       TEXT NOT NULL,
    old_x                INTEGER NOT NULL,
    old_y                INTEGER NOT NULL CHECK(old_y BETWEEN -64 AND 319),
    old_z                INTEGER NOT NULL,
    actor_uuid           TEXT,
    break_token_json     TEXT,
    drop_status_snapshot TEXT NOT NULL CHECK(drop_status_snapshot IN ('SKIP','PENDING','SUBMITTED','OBSERVED','UNKNOWN')),
    fire_status          TEXT NOT NULL CHECK(fire_status IN (
        'NOT_ELIGIBLE_PRE_BOUNDARY',
        'PENDING',
        'BOUNDARY_RESERVED',
        'DENIED_POST_BOUNDARY',
        'EXECUTING',
        'FIRED',
        'ABORTED_NO_REPLAY_PRE_EXEC',
        'UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY'
    )),
    reason_code          TEXT NOT NULL CHECK(length(reason_code) > 0),
    updated_epoch_ms     INTEGER NOT NULL CHECK(updated_epoch_ms >= 0),
    PRIMARY KEY (placement_id, placement_gen),
    FOREIGN KEY (placement_id, placement_gen) REFERENCES drop_ledger(placement_id, placement_gen),
    CHECK(drop_status_snapshot <> 'SKIP' OR fire_status = 'NOT_ELIGIBLE_PRE_BOUNDARY'),
    CHECK(fire_status NOT IN ('NOT_ELIGIBLE_PRE_BOUNDARY','PENDING') OR script_boundary_id IS NULL),
    CHECK(fire_status NOT IN ('BOUNDARY_RESERVED','DENIED_POST_BOUNDARY','EXECUTING','FIRED','ABORTED_NO_REPLAY_PRE_EXEC','UNKNOWN_PARTIAL_OR_UNPROVED_NO_REPLAY') OR script_boundary_id IS NOT NULL),
    CHECK(fire_status NOT IN ('BOUNDARY_RESERVED','EXECUTING','FIRED') OR (actor_uuid IS NOT NULL AND break_token_json IS NOT NULL AND drop_status_snapshot = 'OBSERVED'))
);
CREATE INDEX idx_break_script_audit_def ON break_script_audit(block_def_id, fire_status);
CREATE INDEX idx_break_script_audit_nonterminal ON break_script_audit(fire_status) WHERE fire_status IN ('PENDING','BOUNDARY_RESERVED','EXECUTING');

-- 17. 稼働中レッドストーンパルス台帳（V5-08: block_def_id 保持、W0-01/R02a: 現行試行 active_boundary_id・直前確定境界 last_committed_boundary_id・延長中 EXTENDING ＆候補期限 pending_expires_* 分離）
CREATE TABLE active_redstone_pulses (
    world_uuid                 TEXT NOT NULL,
    x                          INTEGER NOT NULL,
    y                          INTEGER NOT NULL,
    z                          INTEGER NOT NULL,
    placement_id               TEXT NOT NULL,
    placement_gen              INTEGER NOT NULL CHECK(placement_gen >= 1),
    block_def_id               TEXT NOT NULL REFERENCES block_defs(block_def_id),
    host_material_key          TEXT NOT NULL,
    original_block_data        TEXT NOT NULL,
    expected_after_block_data  TEXT NOT NULL,
    pulse_id                   TEXT NOT NULL UNIQUE,
    pulse_gen                  INTEGER NOT NULL CHECK(pulse_gen >= 1),
    active_boundary_id         TEXT NOT NULL,
    last_committed_boundary_id TEXT NOT NULL,
    origin_json                TEXT NOT NULL,
    pulse_state                TEXT NOT NULL CHECK(pulse_state IN ('PREPARED','POWERED','EXTENDING','RESTORING','UNKNOWN')),
    expires_tick               INTEGER NOT NULL,
    epoch_id                   TEXT NOT NULL,
    expire_epoch_ms            INTEGER NOT NULL,
    pending_expires_tick       INTEGER,
    pending_expire_epoch_ms    INTEGER,
    PRIMARY KEY (world_uuid, x, y, z),
    CHECK(pulse_state != 'EXTENDING' OR (pending_expires_tick IS NOT NULL AND pending_expire_epoch_ms IS NOT NULL)),
    CHECK(pulse_state = 'EXTENDING' OR (pending_expires_tick IS NULL AND pending_expire_epoch_ms IS NULL))
);
CREATE INDEX idx_pulses_def ON active_redstone_pulses(block_def_id, pulse_state);

-- 18. 見積台帳（R07/V6-03: 役割別主体＋全11カテゴリ正準契約バイト列＋基材種別/消費数固定・予定 block_def_id 一意予約）
CREATE TABLE block_quotes (
    quote_id            TEXT PRIMARY KEY NOT NULL CHECK(instr(quote_id, '|') = 0),
    buyer_uuid          TEXT NOT NULL,
    order_kind          TEXT NOT NULL CHECK(order_kind IN ('REGISTER_PAID','MASS_PRODUCE_COIN','MASS_PRODUCE_MATERIAL','CATALOG_BUY_PAID','CATALOG_BUY_FREE')),
    target_block_def_id TEXT NOT NULL,
    base_material_key   TEXT,
    base_material_count INTEGER NOT NULL CHECK(base_material_count IN (0, 64)),
    terms_json          TEXT NOT NULL,
    terms_fingerprint   TEXT NOT NULL CHECK(length(terms_fingerprint) = 64),
    expires_epoch_sec   INTEGER NOT NULL,
    consumed_order_id   TEXT UNIQUE REFERENCES block_orders(order_id),
    created_epoch_sec   INTEGER NOT NULL,
    CHECK(
        (order_kind = 'MASS_PRODUCE_MATERIAL' AND base_material_key IS NOT NULL AND base_material_count = 64)
        OR (order_kind <> 'MASS_PRODUCE_MATERIAL' AND base_material_key IS NULL AND base_material_count = 0)
    )
);
CREATE UNIQUE INDEX uq_quote_register_def ON block_quotes(target_block_def_id) WHERE order_kind = 'REGISTER_PAID';

-- 19. 注文台帳（R07/V6-03: 見積正準バイト列を immutable_terms_json へ無改変転記・基材種別/消費数固定）
CREATE TABLE block_orders (
    order_id                TEXT PRIMARY KEY NOT NULL CHECK(instr(order_id, '|') = 0),
    order_kind              TEXT NOT NULL CHECK(order_kind IN ('REGISTER_PAID','MASS_PRODUCE_COIN','MASS_PRODUCE_MATERIAL','CATALOG_BUY_PAID','CATALOG_BUY_FREE')),
    order_status            TEXT NOT NULL CHECK(order_status IN (
        'CREATED','SINK_SUBMITTING','MATERIAL_DEBITING','HOLD_SUBMITTING','HOLD_ACTIVE',
        'CAPTURING','RELEASING','PAID_PENDING_DELIVERY','DELIVERING',
        'DELIVERED','FAILED_PRE_SETTLEMENT','CANCELLED_PRE_SETTLEMENT','CANCELLED_HOLD_RELEASED',
        'COMMIT_UNKNOWN','RELEASE_UNKNOWN','MATERIAL_DEBIT_UNKNOWN','DELIVERY_UNKNOWN'
    )),
    buyer_uuid              TEXT NOT NULL,
    seller_uuid             TEXT,
    block_def_id            TEXT NOT NULL,
    draft_id                TEXT,
    quote_id                TEXT NOT NULL UNIQUE REFERENCES block_quotes(quote_id),
    submit_request_id       TEXT NOT NULL,
    immutable_terms_json    TEXT NOT NULL,
    currency_id             TEXT NOT NULL CHECK(currency_id = 'fugu_coin'),
    currency_scale          INTEGER NOT NULL CHECK(currency_scale = 2),
    reason_code             TEXT NOT NULL CHECK(instr(reason_code, '|') = 0),
    deployment_id           TEXT NOT NULL,
    control_epoch           INTEGER NOT NULL,
    step_gen                INTEGER NOT NULL CHECK(step_gen >= 0),
    expected_revision       INTEGER NOT NULL CHECK(expected_revision >= 0),
    amount_minor            INTEGER NOT NULL CHECK(amount_minor BETWEEN 0 AND 10000000000),
    quantity                INTEGER NOT NULL CHECK(quantity IN (16, 64)),
    base_material_key       TEXT,
    base_material_count     INTEGER NOT NULL CHECK(base_material_count IN (0, 64)),
    terms_fingerprint       TEXT NOT NULL CHECK(length(terms_fingerprint) = 64),
    quote_expires_epoch_sec INTEGER NOT NULL,
    sink_idempotency_key       TEXT UNIQUE CHECK(sink_idempotency_key IS NULL OR instr(sink_idempotency_key, '|') = 0),
    expected_core_payload_hash TEXT CHECK(expected_core_payload_hash IS NULL OR length(expected_core_payload_hash) = 64),
    hold_idempotency_key       TEXT UNIQUE CHECK(hold_idempotency_key IS NULL OR instr(hold_idempotency_key, '|') = 0),
    capture_idempotency_key    TEXT UNIQUE CHECK(capture_idempotency_key IS NULL OR instr(capture_idempotency_key, '|') = 0),
    release_idempotency_key    TEXT UNIQUE CHECK(release_idempotency_key IS NULL OR instr(release_idempotency_key, '|') = 0),
    core_operation_id          TEXT,
    material_attempt_id        TEXT,
    delivery_attempt_id        TEXT,
    terminal_reason            TEXT,
    created_epoch_sec          INTEGER NOT NULL,
    updated_epoch_sec          INTEGER NOT NULL,
    UNIQUE(buyer_uuid, submit_request_id),
    CHECK(
        (order_kind = 'REGISTER_PAID' AND quantity = 16 AND draft_id IS NOT NULL AND amount_minor IN (150000, 250000, 350000) AND seller_uuid IS NULL AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'MASS_PRODUCE_COIN' AND quantity = 64 AND amount_minor = 10000 AND seller_uuid IS NULL AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'MASS_PRODUCE_MATERIAL' AND quantity = 64 AND amount_minor = 0 AND seller_uuid IS NULL AND base_material_key IS NOT NULL AND base_material_count = 64)
        OR (order_kind = 'CATALOG_BUY_PAID' AND quantity = 64 AND amount_minor BETWEEN 1 AND 10000000000 AND seller_uuid IS NOT NULL AND buyer_uuid <> seller_uuid AND base_material_key IS NULL AND base_material_count = 0)
        OR (order_kind = 'CATALOG_BUY_FREE' AND quantity = 64 AND amount_minor = 0 AND seller_uuid IS NOT NULL AND buyer_uuid <> seller_uuid AND base_material_key IS NULL AND base_material_count = 0)
    ),
    CHECK(sink_idempotency_key IS NULL OR (expected_core_payload_hash IS NOT NULL AND length(expected_core_payload_hash) = 64)),
    CHECK(order_status <> 'SINK_SUBMITTING' OR (sink_idempotency_key IS NOT NULL AND expected_core_payload_hash IS NOT NULL AND length(expected_core_payload_hash) = 64))
);
CREATE UNIQUE INDEX uq_register_active_def ON block_orders(block_def_id)
WHERE order_kind = 'REGISTER_PAID'
AND order_status NOT IN ('FAILED_PRE_SETTLEMENT','CANCELLED_PRE_SETTLEMENT');
CREATE INDEX idx_block_orders_buyer ON block_orders(buyer_uuid, order_status);
CREATE INDEX idx_block_orders_def ON block_orders(block_def_id, order_status);
CREATE UNIQUE INDEX uq_order_op ON block_orders(core_operation_id) WHERE core_operation_id IS NOT NULL;

-- 20. 注文状態遷移イベントログ
CREATE TABLE block_order_events (
    event_id          INTEGER PRIMARY KEY AUTOINCREMENT,
    order_id          TEXT NOT NULL REFERENCES block_orders(order_id),
    boundary_id       TEXT,
    from_status       TEXT,
    to_status         TEXT NOT NULL,
    detail_code       TEXT NOT NULL,
    created_epoch_sec INTEGER NOT NULL
);

-- 21. 汎用排他・長期権利フェンス台帳（W0-01/R05: fugu-blocks 内部排他専用、外部未確定 COMMITTED_AWAITING_ANCHOR も一意制約・全照会の排他対象へ包含、次境界 PRE_BOUNDARY または FENCE_GC のみで外部確定検証後に RELEASED 化）
CREATE TABLE operation_fences (
    fence_id          TEXT PRIMARY KEY NOT NULL,
    resource_key      TEXT NOT NULL,
    owner_kind        TEXT NOT NULL CHECK(owner_kind IN ('ORDER','WORLD_PHYSICAL','DROP','BREAK_SCRIPT','PULSE','EXTERNAL_ASSET','DRAFT_LIFECYCLE','QUOTE_ORDER','DEF_LIFECYCLE','FENCE_GC')),
    owner_id          TEXT NOT NULL,
    order_id          TEXT REFERENCES block_orders(order_id),
    fence_kind        TEXT NOT NULL CHECK(fence_kind IN ('OP_SHORT_TERM','RIGHT_LONG_TERM')),
    bound_boundary_id TEXT NOT NULL,
    fence_state       TEXT NOT NULL CHECK(fence_state IN ('ACTIVE','COMMITTED_AWAITING_ANCHOR','RELEASED')),
    step_gen          INTEGER NOT NULL CHECK(step_gen >= 0),
    CHECK((owner_kind = 'ORDER' AND order_id IS NOT NULL AND order_id = owner_id) OR (owner_kind <> 'ORDER' AND order_id IS NULL)),
    CHECK(fence_kind <> 'RIGHT_LONG_TERM' OR fence_state IN ('ACTIVE','RELEASED'))
);
CREATE UNIQUE INDEX uq_fence_unreleased_short ON operation_fences(resource_key)
WHERE fence_kind = 'OP_SHORT_TERM' AND fence_state IN ('ACTIVE', 'COMMITTED_AWAITING_ANCHOR');
CREATE UNIQUE INDEX uq_fence_active_long ON operation_fences(resource_key, owner_kind, owner_id)
WHERE fence_kind = 'RIGHT_LONG_TERM' AND fence_state = 'ACTIVE';
CREATE INDEX idx_op_fences_owner ON operation_fences(owner_kind, owner_id, fence_kind, fence_state);
CREATE INDEX idx_op_fences_boundary ON operation_fences(bound_boundary_id, fence_state);

-- 22. 在庫消費・交付試行台帳（W0-01/R01/V5-02: 1試行=1 boundary_id、予約世代・系譜指紋・ライブ構造指紋を専用列で永続化）
CREATE TABLE asset_attempts (
    attempt_id          TEXT PRIMARY KEY NOT NULL,
    boundary_id         TEXT NOT NULL UNIQUE,
    order_id            TEXT NOT NULL REFERENCES block_orders(order_id),
    actor_uuid          TEXT NOT NULL,
    session_gen         TEXT NOT NULL,
    action              TEXT NOT NULL CHECK(action IN ('DEBIT','GRANT')),
    expected_asset_gen  INTEGER NOT NULL CHECK(expected_asset_gen >= 1),
    lineage_fingerprint TEXT NOT NULL CHECK(length(lineage_fingerprint) = 64),
    live_state_ver      TEXT NOT NULL CHECK(length(live_state_ver) = 64),
    before_json         TEXT NOT NULL,
    after_json          TEXT NOT NULL,
    receipt_key         TEXT NOT NULL UNIQUE,
    save_nonce          TEXT NOT NULL UNIQUE,
    evidence_json       TEXT,
    phase               TEXT NOT NULL CHECK(phase IN ('PREPARED','SUBMITTED','PROVED','NO_EFFECT','UNKNOWN')),
    created_epoch_sec   INTEGER NOT NULL,
    updated_epoch_sec   INTEGER NOT NULL,
    FOREIGN KEY (actor_uuid, expected_asset_gen) REFERENCES player_asset_gen_reservations(actor_uuid, reserved_gen)
);
CREATE UNIQUE INDEX uq_active_attempt ON asset_attempts(order_id, action) WHERE phase <> 'NO_EFFECT';

-- 23. 注文単位 world 画像参照台帳（W0-01a: PUT 成功後の正当な課金拒否/取消時は共有参照残存なら RELEASED_POST_PUT_SHARED、最終参照のみ RETAINED_ORPHAN へ終端し PUT_CONFIRMED 残留を構造防止）
CREATE TABLE world_asset_uses (
    order_id TEXT PRIMARY KEY NOT NULL REFERENCES block_orders(order_id),
    sha256   TEXT NOT NULL REFERENCES world_texture_assets(sha256),
    phase    TEXT NOT NULL CHECK(phase IN ('RESERVED','PUT_SUBMITTED','PUT_UNKNOWN','PUT_CONFIRMED','BOUND_ACTIVE','RELEASED_PRE_PUT','RELEASED_POST_PUT_SHARED','RETAINED_ORPHAN'))
);

-- 24. 外部アンカー対照・一意連番（AnchorPublishGate 直列化・anchor_seq == wal_line_seq × boundary_step_seq）・静止復元マニフェスト＆4領域独立正本ダイジェスト鎖（W0-01 / APR-16 / APR-22 / APR-26: 全 CHECK NULL 罠排除・ローカル先行復元拒否）
CREATE TABLE integrity_checkpoints (
    anchor_seq                 INTEGER PRIMARY KEY CHECK(anchor_seq >= 1),
    wal_line_seq               INTEGER NOT NULL UNIQUE CHECK(wal_line_seq = anchor_seq),
    boundary_id                TEXT NOT NULL CHECK(length(boundary_id) > 0),
    boundary_step_seq          INTEGER NOT NULL CHECK(boundary_step_seq >= 1),
    boundary_phase             TEXT NOT NULL CHECK(boundary_phase IN ('INIT_EMPTY','PRE_BOUNDARY','INTERMEDIATE_UPDATE','COMMITTED_BOUNDARY','LOCAL_COMMIT','RESTORE_SEAL')),
    boundary_outcome           TEXT,
    boundary_domain            TEXT NOT NULL CHECK(boundary_domain IN ('INIT','RESTORE','WORLD_PHYSICAL','DROP','BREAK_SCRIPT','ORDER_PAYMENT','QUOTE_ORDER','ASSET_INVENTORY','PULSE','EXTERNAL_ASSET','DRAFT_LIFECYCLE','DEF_LIFECYCLE','FENCE_GC')),
    boundary_ref_id            TEXT NOT NULL CHECK(length(boundary_ref_id) > 0),
    deployment_id              TEXT NOT NULL CHECK(length(deployment_id) > 0),
    control_epoch              INTEGER NOT NULL CHECK(control_epoch >= 0),
    restore_set_id             TEXT NOT NULL CHECK(length(restore_set_id) > 0),
    restore_manifest_sha256    TEXT CHECK(restore_manifest_sha256 IS NULL OR length(restore_manifest_sha256) = 64),
    supersedes_restore_set_id  TEXT CHECK(supersedes_restore_set_id IS NULL OR length(supersedes_restore_set_id) > 0),
    supersedes_anchor_seq      INTEGER CHECK(supersedes_anchor_seq IS NULL OR supersedes_anchor_seq >= 1),
    restored_from_local_seq    INTEGER CHECK(restored_from_local_seq IS NULL OR restored_from_local_seq >= 1),
    schema_version             INTEGER NOT NULL CHECK(schema_version = 1),
    canonical_state_digest     TEXT NOT NULL CHECK(length(canonical_state_digest) = 64),
    event_chain_digest         TEXT NOT NULL CHECK(length(event_chain_digest) = 64),
    prev_chain_digest          TEXT NOT NULL CHECK(length(prev_chain_digest) = 64),
    core_independent_digest    TEXT NOT NULL CHECK(length(core_independent_digest) = 64),
    world_independent_digest   TEXT NOT NULL CHECK(length(world_independent_digest) = 64),
    players_independent_digest TEXT NOT NULL CHECK(length(players_independent_digest) = 64),
    gateway_independent_digest TEXT NOT NULL CHECK(length(gateway_independent_digest) = 64),
    created_epoch_ms           INTEGER NOT NULL CHECK(created_epoch_ms >= 0),
    UNIQUE(boundary_id, boundary_step_seq),
    CHECK(
        (boundary_phase = 'INIT_EMPTY' AND boundary_domain = 'INIT' AND anchor_seq = 1 AND boundary_step_seq = 1 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'PRE_BOUNDARY' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'INTERMEDIATE_UPDATE' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq >= 2 AND boundary_outcome IS NULL AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'COMMITTED_BOUNDARY' AND boundary_domain NOT IN ('INIT','RESTORE') AND anchor_seq >= 2 AND boundary_step_seq >= 2 AND boundary_outcome IS NOT NULL AND length(boundary_outcome) > 0 AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'LOCAL_COMMIT' AND boundary_domain IN ('DRAFT_LIFECYCLE','QUOTE_ORDER','DEF_LIFECYCLE','FENCE_GC') AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NOT NULL AND length(boundary_outcome) > 0 AND restore_manifest_sha256 IS NULL AND supersedes_restore_set_id IS NULL AND supersedes_anchor_seq IS NULL AND restored_from_local_seq IS NULL)
        OR (boundary_phase = 'RESTORE_SEAL' AND boundary_domain = 'RESTORE' AND anchor_seq >= 2 AND boundary_step_seq = 1 AND boundary_outcome IS NOT NULL AND boundary_outcome = 'RESTORED_NEW_GENERATION' AND restore_manifest_sha256 IS NOT NULL AND length(restore_manifest_sha256) = 64 AND supersedes_restore_set_id IS NOT NULL AND length(supersedes_restore_set_id) > 0 AND supersedes_anchor_seq IS NOT NULL AND supersedes_anchor_seq >= 1 AND anchor_seq = supersedes_anchor_seq + 1 AND restored_from_local_seq IS NOT NULL AND restored_from_local_seq >= 1 AND restored_from_local_seq <= supersedes_anchor_seq)
    )
);
CREATE UNIQUE INDEX uq_checkpoint_boundary_pre ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'PRE_BOUNDARY';
CREATE UNIQUE INDEX uq_checkpoint_boundary_commit ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'COMMITTED_BOUNDARY';
CREATE UNIQUE INDEX uq_checkpoint_boundary_local ON integrity_checkpoints(boundary_id) WHERE boundary_phase = 'LOCAL_COMMIT';
CREATE INDEX idx_checkpoint_boundary_seq ON integrity_checkpoints(boundary_id, anchor_seq);

    """;

    /** Schema inventory observed from {@code sqlite_master} plus live PRAGMA read-back. */
    public record SchemaInfo(
            int tableCount,
            int indexCount,
            int uniqueIndexCount,
            int normalIndexCount,
            int triggerCount,
            String journalMode,
            long foreignKeys,
            long synchronous,
            long busyTimeout) {}

    /** Applies every DDL statement. Caller owns transaction boundaries (DDL is transactional in SQLite). */
    public static void applySchema(Connection connection) throws SQLException {
        List<String> statements = splitStatements(DDL);
        try (Statement statement = connection.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }

    /** Splits DDL into statements; trigger bodies (BEGIN...END;) stay intact. */
    static List<String> splitStatements(String ddl) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inTrigger = false;
        for (String rawLine : ddl.split("\n", -1)) {
            String line = rawLine;
            cur.append(line).append("\n");
            String trimmed = line.trim();
            String upper = trimmed.toUpperCase();
            if (upper.startsWith("CREATE TRIGGER")) {
                inTrigger = true;
            }
            if (inTrigger) {
                if (upper.equals("END;")) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    inTrigger = false;
                }
            } else if (trimmed.endsWith(";")) {
                out.add(cur.toString());
                cur.setLength(0);
            }
        }
        String rest = cur.toString().trim();
        if (!rest.isEmpty()) {
            out.add(rest);
        }
        return out;
    }

    public static SchemaInfo inspect(Connection connection) throws SQLException {
        int tables = count(connection,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'");
        int indexes = count(connection,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND sql IS NOT NULL AND name NOT LIKE 'sqlite_%'");
        int uniqueIndexes = count(connection,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='index' AND sql IS NOT NULL "
                        + "AND upper(sql) LIKE 'CREATE UNIQUE INDEX%'");
        int triggers = count(connection,
                "SELECT COUNT(*) FROM sqlite_master WHERE type='trigger' AND name NOT LIKE 'sqlite_%'");
        String mode = null;
        long fk = -1;
        long sync = -1;
        long busy = -1;
        try (Statement st = connection.createStatement()) {
            try (ResultSet rs = st.executeQuery("PRAGMA journal_mode")) {
                if (rs.next()) { mode = rs.getString(1); }
            }
            try (ResultSet rs = st.executeQuery("PRAGMA foreign_keys")) {
                if (rs.next()) { fk = rs.getLong(1); }
            }
            try (ResultSet rs = st.executeQuery("PRAGMA synchronous")) {
                if (rs.next()) { sync = rs.getLong(1); }
            }
            try (ResultSet rs = st.executeQuery("PRAGMA busy_timeout")) {
                if (rs.next()) { busy = rs.getLong(1); }
            }
        }
        return new SchemaInfo(tables, indexes, uniqueIndexes, indexes - uniqueIndexes,
                triggers, mode, fk, sync, busy);
    }

    /**
     * Frozen schema objects keyed by object name (24 tables + 32 indexes + 2
     * triggers), values are whitespace-normalized CREATE statements derived
     * from {@link #DDL}. Used for exact {@code sqlite_master.sql} body checks.
     */
    public static Map<String, String> expectedSchemaObjects() {
        Map<String, String> objects = new LinkedHashMap<>();
        for (String statement : splitStatements(DDL)) {
            String normalized = normalizeSchemaSql(statement);
            if (normalized.isEmpty()) {
                continue;
            }
            String name = schemaObjectName(normalized);
            if (name == null) {
                throw new IllegalStateException("cannot parse frozen DDL statement: " + normalized);
            }
            if (objects.put(name, normalized) != null) {
                throw new IllegalStateException("duplicate frozen schema object: " + name);
            }
        }
        return Map.copyOf(objects);
    }

    private static String schemaObjectName(String normalizedStatement) {
        String[] tokens = normalizedStatement.split(" ");
        if (tokens.length < 3 || !"CREATE".equals(tokens[0])) {
            return null;
        }
        String raw;
        switch (tokens[1]) {
            case "TABLE", "TRIGGER" -> raw = tokens[2];
            case "INDEX" -> raw = tokens[2];
            case "UNIQUE" -> {
                if (tokens.length < 4 || !"INDEX".equals(tokens[2])) {
                    return null;
                }
                raw = tokens[3];
            }
            default -> {
                return null;
            }
        }
        if (raw.length() >= 2
                && ((raw.startsWith("\"") && raw.endsWith("\""))
                        || (raw.startsWith("`") && raw.endsWith("`"))
                        || (raw.startsWith("[") && raw.endsWith("]")))) {
            return raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    /**
     * Normalizes a CREATE statement for body comparison: full-line {@code --}
     * comments removed, trailing semicolon removed, whitespace runs outside
     * string literals collapsed to single spaces, ends trimmed. Applied
     * identically to the frozen DDL and to {@code sqlite_master.sql} rows.
     */
    public static String normalizeSchemaSql(String sql) {
        StringBuilder withoutComments = new StringBuilder();
        for (String line : sql.split("\n", -1)) {
            if (line.trim().startsWith("--")) {
                continue;
            }
            withoutComments.append(line).append('\n');
        }
        String s = withoutComments.toString();
        StringBuilder out = new StringBuilder(s.length());
        boolean inSingle = false;
        boolean inDouble = false;
        boolean pendingSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inSingle) {
                out.append(c);
                if (c == '\'') {
                    if (i + 1 < s.length() && s.charAt(i + 1) == '\'') {
                        out.append('\'');
                        i++;
                    } else {
                        inSingle = false;
                    }
                }
                continue;
            }
            if (inDouble) {
                out.append(c);
                if (c == '"') {
                    inDouble = false;
                }
                continue;
            }
            if (c == '\'') {
                if (pendingSpace && out.length() > 0) {
                    out.append(' ');
                }
                pendingSpace = false;
                inSingle = true;
                out.append(c);
            } else if (c == '"') {
                if (pendingSpace && out.length() > 0) {
                    out.append(' ');
                }
                pendingSpace = false;
                inDouble = true;
                out.append(c);
            } else if (Character.isWhitespace(c)) {
                pendingSpace = true;
            } else {
                if (pendingSpace && out.length() > 0) {
                    out.append(' ');
                }
                pendingSpace = false;
                out.append(c);
            }
        }
        String result = out.toString().trim();
        if (result.endsWith(";")) {
            result = result.substring(0, result.length() - 1).trim();
        }
        return result;
    }

    /**
     * Exact {@code sqlite_master.sql} body comparison against the frozen DDL:
     * every table/index/trigger name must be present with an identical
     * normalized CREATE body, and no extra named objects may exist. Returns
     * human-readable mismatch descriptions (empty when bodies match exactly).
     * Object counts alone are never sufficient.
     */
    public static List<String> schemaBodyMismatches(Connection connection) throws SQLException {
        Map<String, String> expected = new TreeMap<>(expectedSchemaObjects());
        Map<String, String> actual = new TreeMap<>();
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(
                        "SELECT name, sql FROM sqlite_master WHERE sql IS NOT NULL"
                                + " AND name NOT LIKE 'sqlite_%'")) {
            while (rs.next()) {
                actual.put(rs.getString(1), normalizeSchemaSql(rs.getString(2)));
            }
        }
        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String actualSql = actual.get(e.getKey());
            if (actualSql == null) {
                problems.add("missing-object:" + e.getKey());
            } else if (!actualSql.equals(e.getValue())) {
                problems.add("body-mismatch:" + e.getKey());
            }
        }
        for (String name : actual.keySet()) {
            if (!expected.containsKey(name)) {
                problems.add("unexpected-object:" + name);
            }
        }
        return problems;
    }

    private static int count(Connection connection, String sql) throws SQLException {
        try (Statement st = connection.createStatement();
                ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /**
     * Fails closed unless the 24/32(22+10)/2 inventory matches the frozen DDL.
     * When {@code requireWalAndForeignKeys} is true, also requires
     * {@code journal_mode=wal} and {@code foreign_keys=1} on this connection.
     */
    public static SchemaInfo verifySchema(Connection connection, boolean requireWalAndForeignKeys)
            throws SQLException {
        SchemaInfo info = inspect(connection);
        List<String> problems = new ArrayList<>();
        if (info.tableCount() != EXPECTED_TABLE_COUNT) {
            problems.add("tableCount=" + info.tableCount() + " expected " + EXPECTED_TABLE_COUNT);
        }
        if (info.indexCount() != EXPECTED_INDEX_COUNT) {
            problems.add("indexCount=" + info.indexCount() + " expected " + EXPECTED_INDEX_COUNT);
        }
        if (info.uniqueIndexCount() != EXPECTED_UNIQUE_INDEX_COUNT) {
            problems.add("uniqueIndexCount=" + info.uniqueIndexCount()
                    + " expected " + EXPECTED_UNIQUE_INDEX_COUNT);
        }
        if (info.normalIndexCount() != EXPECTED_NORMAL_INDEX_COUNT) {
            problems.add("normalIndexCount=" + info.normalIndexCount()
                    + " expected " + EXPECTED_NORMAL_INDEX_COUNT);
        }
        if (info.triggerCount() != EXPECTED_TRIGGER_COUNT) {
            problems.add("triggerCount=" + info.triggerCount() + " expected " + EXPECTED_TRIGGER_COUNT);
        }
        // Counts alone are not enough: the sqlite_master.sql bodies of all
        // 58 frozen objects must match the normalized frozen DDL exactly.
        problems.addAll(schemaBodyMismatches(connection));
        if (requireWalAndForeignKeys) {
            if (!"wal".equalsIgnoreCase(info.journalMode())) {
                problems.add("journal_mode=" + info.journalMode() + " expected wal");
            }
            if (info.foreignKeys() != 1L) {
                problems.add("foreign_keys=" + info.foreignKeys() + " expected 1");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Blocks schema verification failed: " + String.join("; ", problems));
        }
        return info;
    }

    public static SchemaInfo verifySchema(Connection connection) throws SQLException {
        return verifySchema(connection, true);
    }
}
