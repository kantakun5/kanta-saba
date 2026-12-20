package dev.fugu.api.plaza;

import java.util.UUID;

/**
 * B-304「冒険者広場」の固定契約（ワールド名・世代・所有者・練習キット PDC・権限）。
 * 他レーンと共有する単一定義元であり、実行時設定値と混ぜない。
 */
public final class AdventurePlazaConstants {

    /** 専用チュートリアル・拠点ワールドの既定名。 */
    public static final String DEFAULT_WORLD_NAME = "fugu_hub";

    /** 建築設計図 `PlazaBlueprint` の世代。所有証明と全 SPI spec の束縛キー。 */
    public static final int BLUEPRINT_GENERATION = 1;

    /** 広場設定（`PlazaStore` / `plaza-ownership.yml`）の世代。 */
    public static final int CONFIG_GENERATION = 1;

    /** 広場の公共設備・牧場個体を所有するシステム所有者 UID（一般プレイヤーからの回収・変更を拒否する）。 */
    public static final UUID PLAZA_SYSTEM_OWNER =
            UUID.fromString("00000000-0000-0000-0000-000000000304");

    /** 練習キット PDC キーの名前空間。 */
    public static final String TRIAL_KIT_PDC_NAMESPACE = "fugu";

    /** 練習キット PDC キーのキー名。 */
    public static final String TRIAL_KIT_PDC_KEY = "trial_kit_item";

    /** 練習キット PDC の名前付きキー {@code "fugu:trial_kit_item"}（値は BYTE 1）。 */
    public static final String TRIAL_KIT_NAMESPACED_KEY =
            TRIAL_KIT_PDC_NAMESPACE + ":" + TRIAL_KIT_PDC_KEY;

    /** 練習キット品に付ける警告 Lore 行（非イタリック表示）。 */
    public static final String TRIAL_KIT_LORE_LINE = "§7[冒険者練習キット・売却/取引不可]";

    /** 広場所有エンティティ（商人・牧場個体）を示す PDC 名前付きキー。 */
    public static final String PLAZA_OWNED_ENTITY_KEY = "fugu:plaza_owned_entity";

    /** ペット牧場スロットを示す PDC 名前付きキー。 */
    public static final String PLAZA_RANCH_SLOT_KEY = "fugu:plaza_ranch_slot";

    /** 広場利用権限（`/hub` 入場・実効可用性連動の必須権限）。 */
    public static final String PERM_USE = "fugu.plaza.use";

    /** 広場管理権限。 */
    public static final String PERM_ADMIN = "fugu.plaza.admin";

    /** 3秒再生資源の視覚練習試行の生涯上限回数。 */
    public static final int MAX_REGEN_PRACTICE_ATTEMPTS = 3;

    private AdventurePlazaConstants() {}
}
