package com.dex.genbots.bot;

import com.dex.genbots.brain.Brain;
import com.dex.genbots.brain.Persona;
import com.dex.genbots.core.Body;
import com.dex.genbots.core.Input;
import java.util.Random;
import java.util.UUID;
import org.bukkit.entity.Player;

/** One bot online: its body on the server, its keys, its mind and its session. */
public final class Bot {

    private final String name;
    private final UUID uuid;
    private final Body body;
    private final Persona persona;
    private final Random random = new Random();
    private final Input input = new Input();
    private Brain brain;
    private final long joinedAt = System.currentTimeMillis();
    private long sessionEnd;
    private int respawnAt = -1;
    private boolean leaving;
    private boolean departing;
    private Role role = Role.ROAM;

    public Bot(String name, UUID uuid, Body body, Persona persona) {
        this.name = name;
        this.uuid = uuid;
        this.body = body;
        this.persona = persona;
    }

    public Role role() {
        return role;
    }

    public void role(Role role) {
        this.role = role;
    }

    public String name() {
        return name;
    }

    public UUID uuid() {
        return uuid;
    }

    public Body body() {
        return body;
    }

    public Player player() {
        return body.bukkit();
    }

    public Persona persona() {
        return persona;
    }

    public Random random() {
        return random;
    }

    public Input input() {
        return input;
    }

    public Brain brain() {
        return brain;
    }

    public void brain(Brain brain) {
        this.brain = brain;
    }

    public long joinedAt() {
        return joinedAt;
    }

    public long sessionEnd() {
        return sessionEnd;
    }

    public void sessionEnd(long at) {
        this.sessionEnd = at;
    }

    public int respawnAt() {
        return respawnAt;
    }

    public void respawnAt(int tick) {
        this.respawnAt = tick;
    }

    public boolean leaving() {
        return leaving;
    }

    public void leaving(boolean leaving) {
        this.leaving = leaving;
    }

    /** Saying bye: leaves in a few seconds. */
    public boolean departing() {
        return departing;
    }

    public void departing(boolean departing) {
        this.departing = departing;
    }
}
