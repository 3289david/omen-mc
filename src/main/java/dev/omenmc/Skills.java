package dev.omenmc;

import org.bukkit.GameMode;
import org.bukkit.entity.Player;

/** Turns key presses into skill actions, following Valorant's controls. */
public final class Skills {
    private final OmenPlugin plugin;

    Skills(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    public boolean mayUse(Player player) {
        return player.hasPermission("omen.use") && player.getGameMode() != GameMode.SPECTATOR && !player.isDead();
    }

    /** Hotbar slot (0-8) that stands in for an ability key, or -1. */
    public int slotOf(Skill skill) {
        String path = switch (skill) {
            case SHROUDED_STEP -> "controls.shrouded-step-slot";
            case DARK_COVER -> "controls.dark-cover-slot";
            case FROM_THE_SHADOWS -> "controls.from-the-shadows-slot";
            case PARANOIA -> null;
        };
        return path == null ? -1 : plugin.getConfig().getInt(path) - 1;
    }

    public Skill onSlot(int slot) {
        for (Skill skill : Skill.values()) {
            if (slotOf(skill) == slot) return skill;
        }
        return null;
    }

    /** An ability key was pressed. */
    public void press(Player player, Skill skill) {
        if (!mayUse(player)) return;
        if (plugin.ultimate().isShadow(player)) {
            if (skill == Skill.FROM_THE_SHADOWS) plugin.ultimate().cancel(player, "그림자 이동을 취소했습니다");
            return;
        }
        if (plugin.step().isCasting(player)) return;

        States.State state = plugin.states().of(player);
        if (state.aiming == skill) {
            // E throws the smoke; C or Q a second time puts the ability away
            if (skill == Skill.DARK_COVER) throwSmoke(player);
            else cancelAim(player);
            return;
        }
        cancelAim(player);
        long now = States.now();
        switch (skill) {
            case SHROUDED_STEP -> {
                if (state.stepCharges <= 0) {
                    deny(player, "충전 대기 " + seconds(state.stepNextChargeAt - now));
                } else if (plugin.getConfig().getBoolean("shrouded-step.quick-cast")) {
                    plugin.step().cast(player);
                } else {
                    startAim(player, skill);
                }
            }
            case PARANOIA -> {
                if (now < state.paranoiaReadyAt) {
                    deny(player, "재사용 대기 " + seconds(state.paranoiaReadyAt - now));
                } else if (plugin.getConfig().getBoolean("paranoia.quick-cast")) {
                    throwParanoia(player);
                } else {
                    startAim(player, skill);
                }
            }
            case DARK_COVER -> {
                if (state.coverCharges <= 0) {
                    deny(player, "충전 대기 " + seconds(state.coverNextChargeAt - now));
                } else {
                    plugin.darkCover().equip(player);
                    startAim(player, skill);
                }
            }
            case FROM_THE_SHADOWS -> {
                if (now < state.ultReadyAt) {
                    deny(player, "궁극기 재사용 대기 " + seconds(state.ultReadyAt - now));
                } else {
                    plugin.ultMap().open(player);
                }
            }
        }
    }

    /** Primary fire (left button). */
    public void fire(Player player) {
        States.State state = plugin.states().of(player);
        if (state.aiming == null || !mayUse(player)) return;
        if (state.aiming == Skill.SHROUDED_STEP) {
            // the ability stays out while the destination is invalid
            if (plugin.step().cast(player)) cancelAim(player);
        } else if (state.aiming == Skill.PARANOIA) {
            cancelAim(player);
            throwParanoia(player);
        } else if (state.aiming == Skill.DARK_COVER) {
            plugin.darkCover().pushAway(player);
        }
    }

    /** Alternate fire (right button). */
    public void altFire(Player player) {
        States.State state = plugin.states().of(player);
        state.lastRightTick = States.now();
        if (state.aiming == Skill.DARK_COVER) plugin.darkCover().pullCloser(player);
    }

    private void throwParanoia(Player player) {
        plugin.states().of(player).paranoiaReadyAt = States.now() + plugin.ticks("paranoia.cooldown");
        plugin.paranoia().cast(player);
    }

    private void throwSmoke(Player player) {
        States.State state = plugin.states().of(player);
        if (state.coverCharges > 0) plugin.darkCover().cast(player);
        // with a charge left the next orb is ready straight away
        if (state.coverCharges <= 0 || !plugin.getConfig().getBoolean("dark-cover.stay-equipped")) {
            cancelAim(player);
        }
    }

    private void startAim(Player player, Skill skill) {
        plugin.states().of(player).aiming = skill;
        player.playSound(player.getLocation(), "minecraft:block.respawn_anchor.charge", 0.5f, 1.6f);
    }

    public void cancelAim(Player player) {
        plugin.darkCover().restoreReach(player);
        States.State state = plugin.states().of(player);
        if (state.aiming == null) return;
        state.aiming = null;
        plugin.step().clearPreview(player);
        plugin.darkCover().clearPreview(player);
    }

    public void deny(Player player, String message) {
        plugin.hud().flash(player, message);
        player.playSound(player.getLocation(), "minecraft:block.note_block.bass", 0.6f, 0.6f);
    }

    private static String seconds(long ticks) {
        return String.format("%.1f초", Math.max(0, ticks) / 20.0);
    }
}
