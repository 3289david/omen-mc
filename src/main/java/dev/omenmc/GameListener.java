package dev.omenmc;

import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashSet;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;

/** Joining, leaving and dying. */
final class GameListener implements Listener {
    private static final UUID PACK_ID = UUID.nameUUIDFromBytes("omen-mc".getBytes());
    private final OmenPlugin plugin;
    /** Players whose gauntlet was removed from their drops and is owed back. */
    private final Set<UUID> owed = new HashSet<>();

    GameListener(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        plugin.ultimate().recover(player);
        plugin.item().refresh(player);
        if (plugin.getConfig().getBoolean("give-on-join") && player.hasPermission("omen.use")
                && !hasGauntlet(player)) {
            plugin.item().give(player);
        }
        sendPack(player);
    }

    private void sendPack(Player player) {
        String url = plugin.getConfig().getString("resource-pack.url", "");
        if (url.isBlank()) return;
        String sha1 = plugin.getConfig().getString("resource-pack.sha1", "").trim();
        byte[] hash = null;
        if (sha1.matches("[0-9a-fA-F]{40}")) {
            hash = HexFormat.of().parseHex(sha1);
        } else if (!sha1.isEmpty()) {
            plugin.getLogger().warning("resource-pack.sha1 must be 40 hex characters; ignoring it");
        }
        player.addResourcePack(PACK_ID, url, hash, "오멘 리소스팩", plugin.getConfig().getBoolean("resource-pack.required"));
    }

    private boolean hasGauntlet(Player player) {
        for (ItemStack stack : player.getInventory().getContents()) {
            if (plugin.item().is(stack)) return true;
        }
        return false;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        plugin.skills().cancelAim(player);
        plugin.step().abort(player);
        plugin.ultimate().cancel(player, null);
        plugin.paranoia().clear(player);
        plugin.hud().remove(player);
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        plugin.skills().cancelAim(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onPlayerDeath(PlayerDeathEvent event) {
        Player victim = event.getPlayer();
        plugin.skills().cancelAim(victim);
        plugin.step().abort(victim);
        plugin.ultimate().end(victim);
        plugin.paranoia().clear(victim);

        // the gauntlet is bound to its owner
        if (!event.getKeepInventory() && event.getDrops().removeIf(plugin.item()::is)) {
            owed.add(victim.getUniqueId());
        }
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        if (!owed.contains(player.getUniqueId())) return;
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || !owed.remove(player.getUniqueId())) return;
            if (!plugin.item().give(player)) {
                player.sendMessage(Component.text("인벤토리가 가득 차 장갑을 돌려받지 못했습니다. /omen give"));
            }
        });
    }
}
