package mc.arch.skin.bridge

enum class Cape(val uuid: String) {
    MICROSOFT_ACCOUNT("5af20372-79e0-4e1f-80f8-6bd8e3135995"),
    _15TH_ANNIVERSARY("ef9e95b6-48a3-4fd7-93d4-7e7d9448d2f1"),
    VANILLA("7412868d-7be3-429f-b629-ed5074d2455c"),
    TIKTOK("c3cec265-d3dc-4868-a793-b61b0ba10389"),
    PURPLE_HEART("e7fcd100-d7dd-4c6c-a5f2-34bad18a3869"),
    CHERRY_BLOSSOM("30743269-ab43-46e6-b25d-3b50b0f1ed41");

    companion object {
        fun fromPreset(name: String) = entries.firstOrNull { it.name == name }
    }
}
