package de.obey.crown.core.noobf;

import com.j256.ormlite.logger.Level;
import com.j256.ormlite.logger.Logger;
import de.obey.crown.core.command.CoreCommand;
import de.obey.crown.core.command.LocationCommand;
import de.obey.crown.core.data.plugin.Messanger;
import de.obey.crown.core.data.plugin.storage.player.PlayerDataService;
import de.obey.crown.core.data.plugin.Log;
import de.obey.crown.core.data.plugin.sound.Sounds;
import de.obey.crown.core.data.plugin.storage.PluginStorageManager;
import de.obey.crown.core.data.v1.SessionServiceHandler;
import de.obey.crown.core.event.CoreStartEvent;
import de.obey.crown.core.gui.command.CrownGuiCommand;
import de.obey.crown.core.gui.listener.GuiClickListener;
import de.obey.crown.core.gui.listener.GuiCloseListener;
import de.obey.crown.core.handler.LocationHandler;
import de.obey.crown.core.listener.*;
import de.obey.crown.core.util.*;
import lombok.Getter;
import lombok.Setter;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import okhttp3.OkHttpClient;
import org.bstats.bukkit.Metrics;
import org.bukkit.Bukkit;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@Getter
@Setter
public final class CrownCore extends JavaPlugin {

    public static final Log log = new Log();
    private static CrownCore crownCore;
    private boolean ready = false;

    private ExecutorService executor;
    private OkHttpClient okHttpClient;
    private VersionChecker versionChecker;
    private PluginStorageManager pluginStorageManager;
    private SessionServiceHandler sessionServiceHandler;

    private PluginConfig pluginConfig;
    private Messanger messanger;
    private Sounds sounds;

    private PlayerDataService playerDataService;

    /***
     * Ran when the plugin is loaded.
     */
    @Override
    public void onLoad() {
        // this is for the ormlite logger, its INFO by default
        Logger.setGlobalLogLevel(Level.WARNING);

        crownCore = this;
        log.setPlugin(this);

        /*
         * Fixed thread pool n = threadCount.
         * Used for all core and child plugins tasks.
         */
        final int threadCount = getConfig().contains("core-thread-pool") ? getConfig().getInt("core-thread-pool") : 16;
        executor =  Executors.newFixedThreadPool(threadCount, new CoreThreadFactory("CrownWorker"));

        okHttpClient = new OkHttpClient();
        pluginStorageManager = new PluginStorageManager(executor);

        try {
            pluginConfig = new PluginConfig(this);
            messanger = pluginConfig.getMessanger();
            sounds = pluginConfig.getSounds();
        } catch (Throwable e) {
            log.warn("Failed to load PluginConfig in onLoad(): " + e.getMessage());
            e.printStackTrace();
        }
    }

    /***
     * Ran when the plugin is enabled.
     */
    @Override
    public void onEnable() {
        if (pluginConfig == null) {
            log.warn("pluginConfig was null in onEnable()! Attempting initialization now...");
            try {
                pluginConfig = new PluginConfig(this);
                messanger = pluginConfig.getMessanger();
                sounds = pluginConfig.getSounds();
            } catch (Throwable e) {
                log.warn("Failed to initialize PluginConfig in onEnable(): " + e.getMessage());
                e.printStackTrace();
                getServer().getPluginManager().disablePlugin(this);
                return;
            }
        }

        Scheduler.initialize();
        PlaceholderUtil.initialize();
        FloodgateUtil.initialize();

        versionChecker = new VersionChecker(executor, okHttpClient);
        versionChecker.retrieveNewestPluginVersions();
        sessionServiceHandler = new SessionServiceHandler(this, pluginConfig);
        playerDataService = new PlayerDataService(pluginConfig, executor);

        initializeBStats();
        initializeCore();
    }

    /***
     * Ran when the plugin is disabled. Saves Locations, shutdowns connections and stops tasks.
     */
    @Override
    public void onDisable() {
        if (sessionServiceHandler != null) {
            try {
                sessionServiceHandler.shutdown();
            } catch (final Throwable t) {
                log.warn("Error during sessionServiceHandler shutdown: " + t.getMessage());
                t.printStackTrace();
            }
        }

        if (playerDataService != null) {
            try {
                playerDataService.shutdown();
            } catch (final Throwable t) {
                log.warn("Error during playerDataService shutdown: " + t.getMessage());
                t.printStackTrace();
            }
        }

        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(3, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (final InterruptedException e) {
                executor.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }

        if (pluginStorageManager != null) {
            try {
                pluginStorageManager.shutdown();
            } catch (final Throwable t) {
                log.warn("Error during pluginStorageManager shutdown: " + t.getMessage());
                t.printStackTrace();
            }
        }
    }

    /***
     * Initializes metrics for bStats
     */
    private void initializeBStats()  {
        new Metrics(this, 27306);
    }

    /***
     * Loads commands and listener.
     */
    public void initializeCore() {
        loadListener();
        loadCommand();

        getPluginStorageManager().loadPluginDataPlugins();
        getPluginStorageManager().loadPlayerDataPlugins();

        Scheduler.runGlobalTaskLater(this, () -> {
            LocationHandler.loadLocations();
            Teleporter.initialize();
            sendConsoleMessage();
            getServer().getPluginManager().callEvent(new CoreStartEvent(versionChecker));
            ready = true;
        }, 2);
    }

    /***
     * Loads commands.
     */
    private void loadCommand() {
        final LocationCommand locationCommand = new LocationCommand(messanger);
        getCommand("location").setExecutor(locationCommand);
        getCommand("location").setTabCompleter(locationCommand);

        final CoreCommand coreCommand = new CoreCommand(messanger, pluginConfig);
        getCommand("crowncore").setExecutor(coreCommand);
        getCommand("crowncore").setTabCompleter(coreCommand);

        final CrownGuiCommand crownGuiCommand = new CrownGuiCommand(messanger);
        getCommand("crowngui").setExecutor(crownGuiCommand);
        getCommand("crowngui").setTabCompleter(crownGuiCommand);
    }

    /***
     * Loads listener.
     */
    private void loadListener() {
        final PluginManager pluginManager = getServer().getPluginManager();

        pluginManager.registerEvents(new CoreStart(), this);
        pluginManager.registerEvents(new PlayerChat(pluginConfig, sounds), this);
        pluginManager.registerEvents(new PlayerJoin(pluginConfig, versionChecker, playerDataService), this);
        pluginManager.registerEvents(new PlayerLogin(playerDataService), this);
        pluginManager.registerEvents(new PlayerQuit(pluginConfig, playerDataService), this);
        pluginManager.registerEvents(new GuiClickListener(), this);
        pluginManager.registerEvents(new GuiCloseListener(), this);
    }

    /***
     * Returns the CrownCore (plugin) instance.
     * @return CrownCore Instance
     */
    public static CrownCore getInstance() {
        return crownCore;
    }


    /***
     * Sends the initial console message on startup.
     */
    private void sendConsoleMessage() {
        final String pluginName = this.getDescription().getName();
        final String version = this.getDescription().getVersion();
        final String serverVersion = Bukkit.getVersion();
        final TextColor orange = TextColor.fromHexString("#ffd138");

        final Component message = Component.empty()
                .append(Component.text("\n"))
                .append(Component.text("          ╔═════════════════════════════════════════════════╗").color(NamedTextColor.GREEN))
                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)))
                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)
                                .append(Component.text("                ______   _____ \n").color(orange))))
                .append(Component.text("          ║").color(NamedTextColor.GREEN)
                        .append(Component.text("               /\\  ___\\ /\\  __ \\ \n").color(orange)))
                .append(Component.text("          ║").color(NamedTextColor.GREEN)
                        .append(Component.text("               \\ \\ \\____\\ \\ \\/\\ \\ \n").color(orange)))
                .append(Component.text("          ║").color(NamedTextColor.GREEN)
                        .append(Component.text("                \\ \\_____\\\\ \\____/ \n").color(orange)))
                .append(Component.text("          ║").color(NamedTextColor.GREEN)
                        .append(Component.text("                 \\/_____/ \\/____/").color(orange)))
                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)))
                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)
                                .append(Component.text("            ♕    ", orange)
                                        .append(Component.text(pluginName + " v" + version + " \n").color(NamedTextColor.WHITE)))))
                .append(Component.text("          ╠─────────────────────────────────────────────────╣").color(NamedTextColor.GREEN))

                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)))

                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)
                                .append(Component.text("  Author: ").color(NamedTextColor.GRAY)
                                        .append(Component.text("@Obeeyyyy").color(NamedTextColor.WHITE)))))

                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)
                                .append(Component.text("  Discord: ").color(NamedTextColor.GRAY)
                                        .append(Component.text("https://discord.com/invite/bJQRV5GeZg").color(NamedTextColor.WHITE)))))

                .append(Component.text("\n")
                        .append(Component.text("          ║").color(NamedTextColor.GREEN)
                                .append(Component.text("  Server: ").color(NamedTextColor.GRAY)
                                        .append(Component.text(serverVersion).color(NamedTextColor.WHITE)))))

                .append(Component.text("\n")
                        .append(Component.text("          ╚═════════════════════════════════════════════════╝\n").color(NamedTextColor.GREEN)));


        Bukkit.getConsoleSender().sendMessage(message);
    }
}
