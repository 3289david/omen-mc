package dev.omenmc;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;

public final class OmenItem {
    public static final NamespacedKey MODEL = new NamespacedKey("omen", "gauntlet");
    private final OmenPlugin plugin;
    private final NamespacedKey marker;

    OmenItem(OmenPlugin plugin) {
        this.plugin = plugin;
        marker = new NamespacedKey(plugin, "gauntlet");
    }

    public ItemStack create() {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        meta.itemName(Component.text("오멘의 장갑", TextColor.color(0x9B6BFF)));
        List<Component> lore = new ArrayList<>();
        for (Skill skill : Skill.values()) {
            lore.add(line(skill.key() + " : " + skill.title(), NamedTextColor.GRAY));
        }
        lore.add(line("좌클릭 : 공격 / 스킬 발사", NamedTextColor.DARK_GRAY));
        lore.add(line("장갑은 1~4번 칸에 두세요", NamedTextColor.DARK_GRAY));
        meta.lore(lore);
        meta.setItemModel(MODEL);
        meta.setMaxStackSize(1);
        // player base is 1 damage and 4 attack speed
        meta.addAttributeModifier(Attribute.ATTACK_DAMAGE, new AttributeModifier(
                new NamespacedKey("omen", "damage"), plugin.getConfig().getDouble("melee.damage") - 1,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        meta.addAttributeModifier(Attribute.ATTACK_SPEED, new AttributeModifier(
                new NamespacedKey("omen", "speed"), plugin.getConfig().getDouble("melee.attack-speed") - 4,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.MAINHAND));
        enchant(meta);
        // the shimmer would hide the model
        meta.setEnchantmentGlintOverride(false);
        meta.getPersistentDataContainer().set(marker, PersistentDataType.BYTE, (byte) 1);
        stack.setItemMeta(meta);
        return stack;
    }

    private void enchant(ItemMeta meta) {
        var config = plugin.getConfig();
        String path = "melee.enchantments";
        // an older config file has no such section; then the built-in one applies
        ConfigurationSection section = config.isSet(path) || config.getDefaults() == null
                ? config.getConfigurationSection(path)
                : config.getDefaults().getConfigurationSection(path);
        if (section == null) return;
        var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT);
        for (String name : section.getKeys(false)) {
            NamespacedKey key = NamespacedKey.fromString(name);
            Enchantment enchantment = key == null ? null : registry.get(key);
            if (enchantment == null) {
                plugin.getLogger().warning("Unknown enchantment in config: " + name);
            } else if (section.getInt(name) > 0) {
                meta.addEnchant(enchantment, section.getInt(name), true);
            }
        }
    }

    /** Replaces gauntlets handed out earlier so that they carry the current stats. */
    public void refresh(Player player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (is(inventory.getItem(slot))) inventory.setItem(slot, create());
        }
    }

    /** Puts a gauntlet in slots 1-4 if one is free. False if the inventory is full. */
    public boolean give(Player player) {
        var inventory = player.getInventory();
        for (int slot = 0; slot < 4; slot++) {
            ItemStack there = inventory.getItem(slot);
            if (there == null || there.isEmpty()) {
                inventory.setItem(slot, create());
                return true;
            }
        }
        return inventory.addItem(create()).isEmpty();
    }

    private static Component line(String text, NamedTextColor color) {
        return Component.text(text, color).decoration(TextDecoration.ITALIC, false);
    }

    public boolean is(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.hasItemMeta()
                && stack.getItemMeta().getPersistentDataContainer().has(marker, PersistentDataType.BYTE);
    }

    public boolean isHeldBy(Player player) {
        return is(player.getInventory().getItemInMainHand());
    }
}
