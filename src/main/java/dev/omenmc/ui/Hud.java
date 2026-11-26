package dev.omenmc.ui;

import dev.omenmc.OmenPlugin;
import dev.omenmc.Skill;
import dev.omenmc.States;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Action bar with the four skills and a boss bar with the ultimate cooldown. */
public final class Hud {
    private record Flash(String text, long until) {
    }

    private final OmenPlugin plugin;
    private final Map<UUID, BossBar> bars = new HashMap<>();
    private final Map<UUID, Flash> flashes = new HashMap<>();
    /** Text describing what the step preview currently points at. */
    private final Map<UUID, String> destinations = new HashMap<>();

    public Hud(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /** Shows a short message in the action bar for a moment. */
    public void flash(Player player, String text) {
        flashes.put(player.getUniqueId(), new Flash(text, States.now() + 30));
        player.sendActionBar(Component.text(text, NamedTextColor.LIGHT_PURPLE));
    }

    /** Remembers what the step preview points at; null means it cannot be reached. */
    public void destination(Player player, Location spot) {
        destinations.put(player.getUniqueId(), spot == null ? "이동 불가" : String.format("목적지 %.0f블록 (%d, %d, %d)",
                spot.distance(player.getLocation()), spot.getBlockX(), spot.getBlockY(), spot.getBlockZ()));
    }

    public void tick() {
        long now = States.now();
        if (now % 4 != 0) return;
        for (Player player : Bukkit.getOnlinePlayers()) {
            boolean holding = plugin.item().isHeldBy(player);
            if (!holding) {
                hideBar(player);
                continue;
            }
            showBar(player);
            Flash flash = flashes.get(player.getUniqueId());
            if (flash != null && flash.until() > now) {
                player.sendActionBar(Component.text(flash.text(), NamedTextColor.LIGHT_PURPLE));
            } else {
                player.sendActionBar(status(player, now));
            }
        }
    }

    private Component status(Player player, long now) {
        States.State state = plugin.states().of(player);
        if (state.aiming == Skill.SHROUDED_STEP) {
            String target = destinations.getOrDefault(player.getUniqueId(), "조준 중");
            return Component.text("◈ " + target + " · 좌클릭 이동 · C 취소",
                    target.equals("이동 불가") ? NamedTextColor.RED : NamedTextColor.LIGHT_PURPLE);
        }
        if (state.aiming == Skill.PARANOIA) {
            return Component.text("◈ 피해망상 · 좌클릭 발사 · Q 취소", NamedTextColor.LIGHT_PURPLE);
        }
        if (state.aiming == Skill.DARK_COVER) {
            return Component.text(String.format("◈ %s %.0f블록 · E 던지기 · 좌클릭 멀리 · 우클릭 가까이 · R 시점 · 충전 %d",
                    state.coverPhased ? "위상" : "일반", state.coverDistance, state.coverCharges),
                    NamedTextColor.LIGHT_PURPLE);
        }
        if (player.getInventory().getHeldItemSlot() > 3) {
            return Component.text("장갑을 1~4번 칸에 두어야 C·E·X 키가 동작합니다", NamedTextColor.RED);
        }
        TextComponent.Builder line = Component.text();
        for (Skill skill : Skill.values()) {
            String value;
            boolean ready;
            switch (skill) {
                case SHROUDED_STEP -> {
                    ready = state.stepCharges > 0;
                    value = charges(state.stepCharges, plugin.states().maxStepCharges(), state.stepNextChargeAt, now);
                }
                case PARANOIA -> {
                    ready = now >= state.paranoiaReadyAt;
                    value = ready ? "●" : seconds(state.paranoiaReadyAt - now);
                }
                case DARK_COVER -> {
                    ready = state.coverCharges > 0;
                    value = charges(state.coverCharges, plugin.states().maxCharges(), state.coverNextChargeAt, now);
                }
                default -> {
                    long left = plugin.states().ultRemaining(player);
                    ready = left == 0;
                    value = ready ? "●" : clock(left);
                }
            }
            if (skill.ordinal() > 0) line.append(Component.text("  │  ", NamedTextColor.DARK_GRAY));
            Component label = Component.text(skill.key() + " " + skill.title(),
                    ready ? NamedTextColor.WHITE : NamedTextColor.GRAY);
            line.append(label).append(Component.text(" " + value,
                    ready ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.DARK_GRAY));
        }
        return line.build();
    }

    private void showBar(Player player) {
        long left = plugin.states().ultRemaining(player);
        boolean ready = left == 0;
        int total = plugin.states().ultCooldown();
        float progress = ready || total == 0 ? 1f : Math.max(0f, Math.min(1f, 1 - left / (float) total));
        Component name = Component.text(ready ? "그림자 습격 준비 완료 [X]" : "그림자 습격 " + clock(left),
                ready ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.GRAY);
        BossBar bar = bars.get(player.getUniqueId());
        if (bar == null) {
            bar = BossBar.bossBar(name, progress, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
            bars.put(player.getUniqueId(), bar);
            player.showBossBar(bar);
        }
        bar.name(name);
        bar.progress(progress);
    }

    private void hideBar(Player player) {
        BossBar bar = bars.remove(player.getUniqueId());
        if (bar != null) {
            player.hideBossBar(bar);
            player.sendActionBar(Component.empty());
        }
    }

    public void remove(Player player) {
        hideBar(player);
        flashes.remove(player.getUniqueId());
        destinations.remove(player.getUniqueId());
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) remove(player);
    }

    /** Filled and empty dots, followed by the time until the next charge. */
    private static String charges(int count, int max, long nextAt, long now) {
        String dots = "●".repeat(Math.max(0, count)) + "○".repeat(Math.max(0, max - count));
        return nextAt > 0 ? dots + " " + seconds(nextAt - now) : dots;
    }

    private static String clock(long ticks) {
        long total = (long) Math.ceil(ticks / 20.0);
        return String.format("%d:%02d", total / 60, total % 60);
    }

    private static String seconds(long ticks) {
        return (long) Math.ceil(Math.max(0, ticks) / 20.0) + "s";
    }
}
