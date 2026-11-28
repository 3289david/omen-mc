package dev.omenmc;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Per player cooldowns, charges and aim mode. Survives relogs. */
public final class States {
    public static final class State {
        /** Skill currently being aimed, or null. */
        public Skill aiming;
        public int stepCharges;
        /** Tick at which the next step charge arrives; 0 while full. */
        public long stepNextChargeAt;
        public long paranoiaReadyAt;
        public long ultReadyAt;
        public int coverCharges;
        /** Tick at which the next smoke charge arrives; 0 while full. */
        public long coverNextChargeAt;
        /** Dark Cover marker: distance from the eyes and which view it uses. */
        public double coverDistance;
        public boolean coverPhased = true;
        /** The right button counts as held until this tick. */
        public long rightHeldUntil;
        /** The left button counts as held until this tick. */
        public long leftHeldUntil;
        /** True between pressing the left button on a block and letting it go. */
        public boolean leftDigging;
        public long lastDropTick = -100;
        public long lastRightTick = -100;
        public long lastSwingTick = -100;
    }

    private final OmenPlugin plugin;
    private final Map<UUID, State> states = new HashMap<>();

    States(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    public static long now() {
        return Bukkit.getCurrentTick();
    }

    public State of(Player player) {
        return states.computeIfAbsent(player.getUniqueId(), id -> {
            State state = new State();
            state.coverCharges = maxCharges();
            state.stepCharges = maxStepCharges();
            return state;
        });
    }

    public int maxCharges() {
        return Math.max(1, plugin.getConfig().getInt("dark-cover.charges"));
    }

    public int maxStepCharges() {
        return Math.max(1, plugin.getConfig().getInt("shrouded-step.charges"));
    }

    public void useStepCharge(State state) {
        state.stepCharges--;
        if (state.stepNextChargeAt == 0) {
            state.stepNextChargeAt = now() + plugin.ticks("shrouded-step.cooldown");
        }
    }

    /** Gives back a charge when a teleport could not happen after all. */
    public void refundStepCharge(State state) {
        state.stepCharges = Math.min(maxStepCharges(), state.stepCharges + 1);
        if (state.stepCharges == maxStepCharges()) state.stepNextChargeAt = 0;
    }

    public void useCharge(State state) {
        state.coverCharges--;
        if (state.coverNextChargeAt == 0) {
            state.coverNextChargeAt = now() + plugin.ticks("dark-cover.recharge");
        }
    }

    void tick() {
        long now = now();
        int max = maxCharges();
        for (Map.Entry<UUID, State> entry : states.entrySet()) {
            State state = entry.getValue();
            if (state.ultReadyAt == now) announceUlt(entry.getKey());
            int maxSteps = maxStepCharges();
            if (state.stepCharges >= maxSteps) {
                state.stepCharges = maxSteps;
                state.stepNextChargeAt = 0;
            } else if (now >= state.stepNextChargeAt) {
                state.stepCharges++;
                state.stepNextChargeAt = state.stepCharges < maxSteps ? now + plugin.ticks("shrouded-step.cooldown") : 0;
            }
            if (state.coverCharges >= max) {
                state.coverCharges = max;
                state.coverNextChargeAt = 0;
            } else if (now >= state.coverNextChargeAt) {
                state.coverCharges++;
                state.coverNextChargeAt = state.coverCharges < max ? now + plugin.ticks("dark-cover.recharge") : 0;
            }
        }
    }

    private void announceUlt(UUID id) {
        Player player = Bukkit.getPlayer(id);
        if (player != null && plugin.item().isHeldBy(player)) {
            player.playSound(player.getLocation(), "minecraft:block.beacon.activate", 1f, 0.6f);
        }
    }

    public int ultCooldown() {
        return Math.max(0, plugin.ticks("from-the-shadows.cooldown"));
    }

    /** Ticks until the ultimate can be used again. */
    public long ultRemaining(Player player) {
        return Math.max(0, of(player).ultReadyAt - now());
    }

    public void startUltCooldown(Player player) {
        of(player).ultReadyAt = now() + ultCooldown();
    }

    public void reset(Player player) {
        State state = of(player);
        state.stepCharges = maxStepCharges();
        state.stepNextChargeAt = 0;
        state.paranoiaReadyAt = 0;
        state.coverCharges = maxCharges();
        state.coverNextChargeAt = 0;
        state.ultReadyAt = 0;
    }
}
