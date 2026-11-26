package dev.omenmc;

public enum Skill {
    SHROUDED_STEP("어둠의 발걸음", "C", "step"),
    PARANOIA("피해망상", "Q", "paranoia"),
    DARK_COVER("어둠의 장막", "E", "cover"),
    FROM_THE_SHADOWS("그림자 습격", "X", "ult");

    private final String title;
    private final String key;
    private final String id;

    Skill(String title, String key, String id) {
        this.title = title;
        this.key = key;
        this.id = id;
    }

    public String title() { return title; }
    public String key() { return key; }
    public String id() { return id; }

    public static Skill byId(String id) {
        for (Skill skill : values()) {
            if (skill.id.equalsIgnoreCase(id)) return skill;
        }
        return null;
    }
}
