package dev.omenmc;

import io.papermc.paper.event.player.PlayerArmSwingEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * Valorant keys on a vanilla client. The server only sees the drop key, the swap
 * key, the hotbar keys and the mouse, so the player binds them like this:
 * hotbar slot 6 = C, slot 7 = E, slot 8 = X, swap hands = R, drop = Q.
 */
final class InputListener implements Listener {
    private final OmenPlugin plugin;

    InputListener(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /** C, E and X: selecting an ability slot while holding the gauntlet. */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onSlotKey(PlayerItemHeldEvent event) {
        Player player = event.getPlayer();
        if (!plugin.item().is(player.getInventory().getItem(event.getPreviousSlot()))) return;
        Skill skill = plugin.skills().onSlot(event.getNewSlot());
        // the mouse wheel moves one slot at a time; that stays a normal switch
        int distance = Math.abs(event.getNewSlot() - event.getPreviousSlot());
        if (skill != null && Math.min(distance, 9 - distance) > 1) {
            event.setCancelled(true);
            plugin.skills().press(player, skill);
        } else if (plugin.ultimate().isShadow(player)) {
            event.setCancelled(true);
        }
    }

    /** R: switches the Dark Cover view. The gauntlet never changes hands. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (!plugin.item().isHeldBy(player)) return;
        event.setCancelled(true);
        if (plugin.states().of(player).aiming == Skill.DARK_COVER) {
            plugin.darkCover().toggleView(player);
        }
    }

    /** Q */
    @EventHandler(priority = EventPriority.HIGH)
    public void onDrop(PlayerDropItemEvent event) {
        if (!plugin.item().is(event.getItemDrop().getItemStack())) return;
        Player player = event.getPlayer();
        // The gauntlet can never be thrown away; the drop key is a skill key.
        event.setCancelled(true);
        plugin.states().of(player).lastDropTick = States.now();
        // Q on the hotbar leaves the held slot empty; closing a menu does not.
        if (player.getInventory().getItemInMainHand().isEmpty()) {
            // wait until the cancelled drop has put the item back
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && plugin.item().isHeldBy(player)) {
                    plugin.skills().press(player, Skill.PARANOIA);
                }
            });
        }
    }

    /**
     * Left button. The arm swing is used because it also repeats while the button
     * is held against a block.
     */
    @EventHandler
    public void onSwing(PlayerArmSwingEvent event) {
        Player player = event.getPlayer();
        if (event.getHand() != EquipmentSlot.HAND || !plugin.item().isHeldBy(player)) return;
        States.State state = plugin.states().of(player);
        // dropping an item and using a block also swing the arm
        if (States.now() - state.lastDropTick <= 2 || States.now() - state.lastRightTick <= 2) return;
        debug(player, "swing");
        plugin.skills().fire(player);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || event.getAction() == Action.PHYSICAL) return;
        Player player = event.getPlayer();
        if (!plugin.item().isHeldBy(player)) return;
        States.State state = plugin.states().of(player);
        boolean aiming = state.aiming != null;
        // without an ability in hand the mouse behaves normally
        if (!aiming && !plugin.ultimate().isShadow(player)) return;
        if (event.getAction() == Action.LEFT_CLICK_BLOCK && state.aiming == Skill.DARK_COVER) {
            // Let the server track the dig, so it reports when the button is let go.
            // The block itself is protected by onBreak.
            debug(player, "press on block");
            state.leftDigging = true;
            return;
        }
        event.setCancelled(true);
        if (event.getAction().isRightClick()) plugin.skills().altFire(player);
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || !plugin.item().isHeldBy(event.getPlayer())) return;
        if (plugin.states().of(event.getPlayer()).aiming == null) return;
        event.setCancelled(true);
        plugin.skills().altFire(event.getPlayer());
    }

    /** Firing an ability never doubles as a melee hit. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onAttack(EntityDamageByEntityEvent event) {
        if (event.getDamager() instanceof Player player && plugin.item().isHeldBy(player)
                && plugin.states().of(player).aiming != null) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        Player player = event.getPlayer();
        if (plugin.item().isHeldBy(player) && plugin.states().of(player).aiming != null) {
            event.setCancelled(true);
            // The client starts on the block again a few ticks later if still held.
            States.State state = plugin.states().of(player);
            state.leftDigging = false;
            state.leftHeldUntil = Math.max(state.leftHeldUntil, States.now() + 8);
            debug(player, "dig finished");
        }
    }

    /** Releasing the left button, or turning away from the block. */
    @EventHandler
    public void onDigAbort(BlockDamageAbortEvent event) {
        Player player = event.getPlayer();
        States.State state = plugin.states().of(player);
        if (!state.leftDigging) return;
        state.leftDigging = false;
        debug(player, "released");
    }

    private void debug(Player player, String what) {
        if (!plugin.getConfig().getBoolean("debug-input")) return;
        var reach = player.getAttribute(org.bukkit.attribute.Attribute.BLOCK_INTERACTION_RANGE);
        plugin.getLogger().info("[input] " + player.getName() + " t=" + States.now() + " " + what
                + " aiming=" + plugin.states().of(player).aiming
                + " reach=" + (reach == null ? "?" : reach.getValue()));
    }

    /** Switching to another item puts the ability away. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSlotChange(PlayerItemHeldEvent event) {
        plugin.skills().cancelAim(event.getPlayer());
    }

    /** Blocks throwing the gauntlet out through an inventory screen. */
    @EventHandler(ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        boolean dropKey = event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP;
        boolean outside = event.getClickedInventory() == null;
        if ((dropKey && plugin.item().is(event.getCurrentItem()))
                || (outside && plugin.item().is(event.getCursor()))) {
            event.setCancelled(true);
        }
    }

    /** A gauntlet still on the cursor goes back into the inventory. */
    @EventHandler
    public void onInventoryClose(InventoryCloseEvent event) {
        var view = event.getView();
        var cursor = view.getCursor();
        if (!plugin.item().is(cursor)) return;
        if (event.getPlayer().getInventory().addItem(cursor.clone()).isEmpty()) {
            view.setCursor(null);
        }
    }
}
