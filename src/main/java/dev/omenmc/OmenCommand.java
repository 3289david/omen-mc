package dev.omenmc;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class OmenCommand implements TabExecutor {
    private final OmenPlugin plugin;

    OmenCommand(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label,
                             String [] args) {
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "give", "reset" -> admin(sender, sub, args);
            case "reload" -> {
                if (!isAdmin(sender)) return true;
                plugin.reloadConfig();
                Bukkit.getOnlinePlayers().forEach(plugin.item()::refresh);
                say(sender, "설정을 다시 읽었습니다.");
            }
            case "cast", "ult", "map" -> play(sender, sub, args);
            default -> help(sender);
        }
        return true;
    }

    private void admin(CommandSender sender, String sub, String[] args) {
        if (!isAdmin(sender)) return;
        int playerArg = 1;
        Player target = args.length > playerArg ? Bukkit.getPlayerExact(args[playerArg])
                : sender instanceof Player self ? self : null;
        if (target == null) {
            say(sender, "접속 중인 플레이어를 지정하세요.");
            return;
        }
        if (sub.equals("give")) {
            if (plugin.item().give(target)) {
                say(sender, target.getName() + "에게 오멘의 장갑을 지급했습니다.");
            } else {
                say(sender, "인벤토리가 가득 찼습니다.");
            }
        } else {
            plugin.states().reset(target);
            say(sender, target.getName() + "의 쿨타임과 충전을 모두 채웠습니다.");
        }
    }

    private void play(CommandSender sender, String sub, String[] args) {
        if (!(sender instanceof Player player)) {
            say(sender, "게임 안에서만 사용할 수 있습니다.");
            return;
        }
        if (!plugin.item().isHeldBy(player)) {
            say(player, "오멘의 장갑을 손에 들어야 합니다.");
            return;
        }
        if (sub.equals("cast")) {
            Skill skill = args.length > 1 ? Skill.byId(args[1]) : null;
            if (skill == null) {
                say(player, "/omen cast <step|paranoia|cover|ult>");
            } else {
                plugin.skills().press(player, skill);
            }
            return;
        }
        if (sub.equals("map") || args.length == 1) {
            plugin.skills().press(player, Skill.FROM_THE_SHADOWS);
            return;
        }
        if (args.length != 3 && args.length != 4) {
            say(player, "/omen ult <x> [y] <z>");
            return;
        }
        var here = player.getLocation();
        boolean hasY = args.length == 4;
        Double x = coordinate(args[1], here.getX());
        Double y = hasY ? coordinate(args[2], here.getY()) : null;
        Double z = coordinate(args[hasY ? 3 : 2], here.getZ());
        if (x == null || z == null || (hasY && y == null)) {
            say(player, "좌표는 숫자 또는 ~ 형식이어야 합니다.");
            return;
        }
        plugin.skills().cancelAim(player);
        plugin.ultimate().request(player, x, y, z);
    }

    /** Accepts "12", "-3.5", "~" and "~10". */
    private static Double coordinate(String text, double current) {
        try {
            double value;
            if (text.startsWith("~")) {
                value = current + (text.length() == 1 ? 0 : Double.parseDouble(text.substring(1)));
            } else {
                value = Double.parseDouble(text);
            }
            return Double.isFinite(value) ? value : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private boolean isAdmin(CommandSender sender) {
        if (sender.hasPermission("omen.admin")) return true;
        say(sender, "권한이 없습니다.");
        return false;
    }

    private void help(CommandSender sender) {
        say(sender, "C 어둠의 발걸음 · Q 피해망상 · E 어둠의 장막 · X 그림자 습격");
        say(sender, "/omen cast <step|paranoia|cover|ult>, /omen map, /omen ult <x> [y] <z>");
        if (sender.hasPermission("omen.admin")) {
            say(sender, "/omen give|reset [플레이어], /omen reload");
        }
    }

    private static void say(CommandSender sender, String text) {
        sender.sendMessage(Component.text("[Omen] " + text, NamedTextColor.LIGHT_PURPLE));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String label,
                                      String [] args) {
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(List.of("help", "cast", "map", "ult"));
            if (sender.hasPermission("omen.admin")) options.addAll(List.of("give", "reset", "reload"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("cast")) {
            for (Skill skill : Skill.values()) options.add(skill.id());
        } else if (args.length >= 2 && args[0].equalsIgnoreCase("ult")) {
            options.add("~");
        } else if (args.length == 2 && sender.hasPermission("omen.admin")) {
            Bukkit.getOnlinePlayers().forEach(player -> options.add(player.getName()));
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
