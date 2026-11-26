package dev.omenmc;

import dev.omenmc.skill.DarkCover;
import dev.omenmc.skill.FromTheShadows;
import dev.omenmc.skill.Paranoia;
import dev.omenmc.skill.ShroudedStep;
import dev.omenmc.ui.Hud;
import dev.omenmc.ui.UltMap;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.plugin.java.JavaPlugin;

public final class OmenPlugin extends JavaPlugin {
    private OmenItem item;
    private States states;
    private Effects effects;
    private Targets targets;
    private ShroudedStep step;
    private Paranoia paranoia;
    private DarkCover darkCover;
    private FromTheShadows ultimate;
    private UltMap ultMap;
    private Skills skills;
    private Hud hud;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        item = new OmenItem(this);
        states = new States(this);
        effects = new Effects(this);
        targets = new Targets(this);
        step = new ShroudedStep(this);
        paranoia = new Paranoia(this);
        darkCover = new DarkCover(this);
        ultimate = new FromTheShadows(this);
        ultMap = new UltMap(this);
        skills = new Skills(this);
        hud = new Hud(this);

        var plugins = getServer().getPluginManager();
        plugins.registerEvents(new InputListener(this), this);
        plugins.registerEvents(new GameListener(this), this);
        plugins.registerEvents(paranoia, this);
        plugins.registerEvents(darkCover, this);
        plugins.registerEvents(ultimate, this);
        plugins.registerEvents(ultMap, this);

        PluginCommand command = getCommand("omen");
        if (command != null) {
            OmenCommand executor = new OmenCommand(this);
            command.setExecutor(executor);
            command.setTabCompleter(executor);
        }

        // Covers /reload: players already online need their stored state checked.
        Bukkit.getOnlinePlayers().forEach(ultimate::recover);
        Bukkit.getOnlinePlayers().forEach(item::refresh);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
    }

    private void tick() {
        states.tick();
        step.tick();
        paranoia.tick();
        darkCover.tick();
        ultimate.tick();
        effects.tick();
        hud.tick();
    }

    @Override
    public void onDisable() {
        if (ultimate == null) return;
        ultimate.shutdown();
        ultMap.shutdown();
        step.shutdown();
        darkCover.shutdown();
        paranoia.shutdown();
        hud.shutdown();
        effects.shutdown();
    }

    public OmenItem item() { return item; }
    public States states() { return states; }
    public Effects effects() { return effects; }
    public Targets targets() { return targets; }
    public ShroudedStep step() { return step; }
    public Paranoia paranoia() { return paranoia; }
    public DarkCover darkCover() { return darkCover; }
    public FromTheShadows ultimate() { return ultimate; }
    public UltMap ultMap() { return ultMap; }
    public Skills skills() { return skills; }
    public Hud hud() { return hud; }

    public int ticks(String path) {
        return (int) Math.round(getConfig().getDouble(path) * 20);
    }
}
