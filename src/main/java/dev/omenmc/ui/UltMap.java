package dev.omenmc.ui;

import dev.omenmc.OmenPlugin;
import dev.omenmc.Skill;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/** The ultimate's world map: a 9 x 5 top-down grid, north up, that can be moved and zoomed. */
public final class UltMap implements Listener {
    private static final int[] CELL_SIZES = {8, 16, 32, 64, 128, 256, 512};
    private static final int ZOOM_IN = 45;
    private static final int ZOOM_OUT = 46;
    private static final int WEST = 47;
    private static final int NORTH = 48;
    private static final int INFO = 49;
    private static final int SOUTH = 50;
    private static final int EAST = 51;
    private static final int TYPE = 52;
    private static final int CLOSE = 53;

    private static final class Menu implements InventoryHolder {
        Inventory inventory;
        World world;
        int centreX;
        int centreZ;
        int zoom;

        @Override
        public Inventory getInventory() {
            return inventory;
        }

        int x(int slot) {
            return centreX + (slot % 9 - 4) * CELL_SIZES[zoom];
        }

        int z(int slot) {
            return centreZ + (slot / 9 - 2) * CELL_SIZES[zoom];
        }
    }

    private final OmenPlugin plugin;

    public UltMap(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        Location at = player.getLocation();
        open(player, 1, at.getBlockX(), at.getBlockZ());
    }

    private void open(Player player, int zoom, int centreX, int centreZ) {
        Menu menu = new Menu();
        menu.world = player.getWorld();
        menu.centreX = centreX;
        menu.centreZ = centreZ;
        menu.zoom = zoom;
        menu.inventory = Bukkit.createInventory(menu, 54,
                Component.text("그림자 습격 · 한 칸 " + CELL_SIZES[zoom] + "블록 (위=북)", TextColor.color(0x5B2FB0)));

        List<String> step = List.of("지도를 옮깁니다");
        menu.inventory.setItem(ZOOM_IN, icon(Material.SPYGLASS, "확대", List.of()));
        menu.inventory.setItem(ZOOM_OUT, icon(Material.COMPASS, "축소", List.of()));
        menu.inventory.setItem(WEST, icon(Material.ARROW, "← 서쪽", step));
        menu.inventory.setItem(NORTH, icon(Material.ARROW, "↑ 북쪽", step));
        menu.inventory.setItem(INFO, icon(Material.ENDER_EYE, "내 위치로",
                List.of("지도 중심 X " + centreX + "  Z " + centreZ, "칸을 눌러 이동 · X 로 닫기")));
        menu.inventory.setItem(SOUTH, icon(Material.ARROW, "↓ 남쪽", step));
        menu.inventory.setItem(EAST, icon(Material.ARROW, "동쪽 →", step));
        menu.inventory.setItem(TYPE, icon(Material.WRITABLE_BOOK, "좌표 직접 입력", List.of("/omen ult <x> [y] <z>")));
        menu.inventory.setItem(CLOSE, icon(Material.BARRIER, "닫기", List.of()));
        for (int slot = 0; slot < 45; slot++) fill(player, menu, slot);
        player.openInventory(menu.inventory);
    }

    /** Whether the player stands inside the cell. */
    private static boolean isHere(Player player, Menu menu, int slot) {
        double half = CELL_SIZES[menu.zoom] / 2.0;
        Location at = player.getLocation();
        double dx = at.getBlockX() - menu.x(slot);
        double dz = at.getBlockZ() - menu.z(slot);
        return dx >= -half && dx < half && dz >= -half && dz < half;
    }

    private void fill(Player player, Menu menu, int slot) {
        int x = menu.x(slot);
        int z = menu.z(slot);
        boolean here = isHere(player, menu, slot);
        menu.inventory.setItem(slot, here
                ? icon(Material.PLAYER_HEAD, "내 위치", lore(player, menu, x, z))
                : icon(Material.LIGHT_GRAY_STAINED_GLASS_PANE, "X " + x + "  Z " + z, lore(player, menu, x, z)));
        if (here) return;
        // never generates terrain just to draw the map
        menu.world.getChunkAtAsync(x >> 4, z >> 4, false).thenAccept(chunk -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (chunk == null) {
                menu.inventory.setItem(slot, icon(Material.GRAY_STAINED_GLASS_PANE, "미탐색  X " + x + "  Z " + z,
                        lore(player, menu, x, z)));
                return;
            }
            int top = menu.world.getEnvironment() == World.Environment.NETHER
                    ? 64 : menu.world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE);
            Block block = menu.world.getBlockAt(x, top, z);
            List<String> lines = lore(player, menu, x, z);
            lines.add(0, "높이 " + top);
            menu.inventory.setItem(slot, icon(mapIcon(block.getType()), "X " + x + "  Z " + z, lines));
        }));
    }

    private List<String> lore(Player player, Menu menu, int x, int z) {
        List<String> lines = new ArrayList<>();
        Location from = player.getLocation();
        lines.add("거리 " + (int) Math.hypot(x - from.getBlockX(), z - from.getBlockZ()) + "블록");
        int half = CELL_SIZES[menu.zoom] / 2;
        var team = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(player.getName());
        if (team != null) {
            for (Player other : menu.world.getPlayers()) {
                Location at = other.getLocation();
                if (!other.equals(player) && team.hasEntry(other.getName())
                        && Math.abs(at.getBlockX() - x) <= half && Math.abs(at.getBlockZ() - z) <= half) {
                    lines.add("아군: " + other.getName());
                }
            }
        }
        return lines;
    }

    private static Material mapIcon(Material type) {
        return switch (type) {
            case WATER, SEAGRASS, TALL_SEAGRASS, KELP, KELP_PLANT, BUBBLE_COLUMN -> Material.BLUE_CONCRETE;
            case LAVA -> Material.ORANGE_CONCRETE;
            case AIR, CAVE_AIR, VOID_AIR -> Material.BLACK_CONCRETE;
            case SHORT_GRASS, TALL_GRASS, FERN, LARGE_FERN -> Material.GRASS_BLOCK;
            case SNOW -> Material.SNOW_BLOCK;
            default -> type.isItem() ? type : Material.GRASS_BLOCK;
        };
    }

    private static ItemStack icon(Material material, String name, List<String> lines) {
        ItemStack stack = new ItemStack(material);
        ItemMeta meta = stack.getItemMeta();
        meta.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE).decoration(TextDecoration.ITALIC, false));
        meta.lore(lines.stream()
                .map(line -> (Component) Component.text(line, NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                .toList());
        stack.setItemMeta(meta);
        return stack;
    }

    @EventHandler
    public void onClick(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Menu menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        // pressing the ultimate key again puts the map away
        if (event.getClick() == ClickType.NUMBER_KEY
                && event.getHotbarButton() == plugin.skills().slotOf(Skill.FROM_THE_SHADOWS)) {
            Bukkit.getScheduler().runTask(plugin, () -> player.closeInventory());
            return;
        }
        if (event.getClickedInventory() != menu.inventory) return;
        int slot = event.getSlot();
        if (slot < 45 && isHere(player, menu, slot)) return;
        // opening or closing inventories must wait until the click is done
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory() != menu.inventory) return;
            int cell = CELL_SIZES[menu.zoom];
            if (slot < 45) {
                player.closeInventory();
                plugin.ultimate().request(player, menu.x(slot) + 0.5, null, menu.z(slot) + 0.5);
                return;
            }
            switch (slot) {
                case ZOOM_IN -> open(player, Math.max(0, menu.zoom - 1), menu.centreX, menu.centreZ);
                case ZOOM_OUT -> open(player, Math.min(CELL_SIZES.length - 1, menu.zoom + 1), menu.centreX, menu.centreZ);
                case WEST -> open(player, menu.zoom, menu.centreX - 4 * cell, menu.centreZ);
                case EAST -> open(player, menu.zoom, menu.centreX + 4 * cell, menu.centreZ);
                case NORTH -> open(player, menu.zoom, menu.centreX, menu.centreZ - 2 * cell);
                case SOUTH -> open(player, menu.zoom, menu.centreX, menu.centreZ + 2 * cell);
                case INFO -> open(player, menu.zoom, player.getLocation().getBlockX(), player.getLocation().getBlockZ());
                case TYPE -> {
                    player.closeInventory();
                    player.sendMessage(Component.text("[여기를 눌러 좌표 입력]  /omen ult <x> [y] <z>",
                            NamedTextColor.LIGHT_PURPLE).clickEvent(ClickEvent.suggestCommand("/omen ult ")));
                }
                case CLOSE -> player.closeInventory();
                default -> {
                }
            }
        });
    }

    @EventHandler
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Menu) event.setCancelled(true);
    }

    public void shutdown() {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getOpenInventory().getTopInventory().getHolder() instanceof Menu) {
                player.closeInventory();
            }
        }
    }
}
