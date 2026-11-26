package dev.omenmc;

import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.scoreboard.Team;

/** Who may be hit by whom. */
public final class Targets {
    private final OmenPlugin plugin;

    Targets(OmenPlugin plugin) {
        this.plugin = plugin;
    }

    /** Anyone other than the caster who can be affected at all, ally or not. */
    @SuppressWarnings("deprecation") // World#getPVP is still the cross-version way
    public boolean canAffect(Player caster, LivingEntity target) {
        if (target.equals(caster) || target.isDead() || !target.isValid() || target.isInvulnerable()
                || target instanceof ArmorStand) {
            return false;
        }
        if (target instanceof Player player) {
            GameMode mode = player.getGameMode();
            return mode != GameMode.CREATIVE && mode != GameMode.SPECTATOR && target.getWorld().getPVP();
        }
        return true;
    }

    public boolean isEnemy(Player caster, LivingEntity target) {
        return canAffect(caster, target)
                && (plugin.getConfig().getBoolean("friendly-fire") || !isFriend(caster, target));
    }

    /** A teammate, or a pet of the caster or of a teammate. */
    public boolean isFriend(Player caster, LivingEntity target) {
        if (isAlly(caster, target)) return true;
        if (target instanceof Tameable pet && pet.getOwnerUniqueId() != null) {
            if (pet.getOwnerUniqueId().equals(caster.getUniqueId())) return true;
            Player owner = Bukkit.getPlayer(pet.getOwnerUniqueId());
            return owner != null && isAlly(caster, owner);
        }
        return false;
    }

    private boolean isAlly(Player caster, LivingEntity other) {
        Team team = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(caster.getName());
        if (team == null) return false;
        return other instanceof Player player ? team.hasEntry(player.getName()) : team.hasEntity(other);
    }
}
