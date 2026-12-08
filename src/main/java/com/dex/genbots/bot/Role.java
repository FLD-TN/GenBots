package com.dex.genbots.bot;

/**
 * What a bot is on the server for (owner 08/12): standing about the spawn in good gear, roaming outside it to fight,
 * or living for its clan (cube base, generators, warzone map generators).
 */
public enum Role {
    SPAWN_AFK("afk spawn"),
    ROAM("pvp"),
    CLAN("bang");

    private final String label;

    Role(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
