package com.helpchat.redisbungeeexpansion;

import com.google.common.io.ByteArrayDataOutput;
import com.google.common.io.ByteStreams;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import me.clip.placeholderapi.expansion.Cacheable;
import me.clip.placeholderapi.expansion.Configurable;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.clip.placeholderapi.expansion.Taskable;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.scheduler.BukkitTask;

public final class RedisBungeeExpansion extends PlaceholderExpansion
        implements PluginMessageListener, Taskable, Cacheable, Configurable {

    private final Map<String, Integer> servers = new ConcurrentHashMap<>();
    private int total = 0;
    private final String CHANNEL = "legacy:redisbungee";
    private int fetchInterval = 60;
    private boolean registered = false;

    private BukkitTask bukkitTask;
    private Object foliaTask;

    private static final boolean FOLIA = detectFolia();

    private static boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    public RedisBungeeExpansion() {
        if (!this.registered) {
            Bukkit.getMessenger().registerOutgoingPluginChannel(this.getPlaceholderAPI(), this.CHANNEL);
            Bukkit.getMessenger().registerIncomingPluginChannel(this.getPlaceholderAPI(), this.CHANNEL, this);
            this.registered = true;
        }
    }

    public boolean register() {
        List<String> srvs = this.getStringList("tracked_servers");
        if (srvs != null && !srvs.isEmpty()) {
            for (String s : srvs) {
                this.servers.put(s, 0);
            }
        }
        Object interval = this.get("check_interval", 30);
        if (interval instanceof Number) {
            this.fetchInterval = ((Number) interval).intValue();
        }
        return super.register();
    }

    public String getIdentifier() {
        return "redisbungee";
    }

    public boolean canRegister() {
        return true;
    }

    public String getAuthor() {
        return "clip";
    }

    public String getVersion() {
        return "2.0.1";
    }

    public Map<String, Object> getDefaults() {
        HashMap<String, Object> defaults = new HashMap<>();
        defaults.put("check_interval", 30);
        defaults.put("tracked_servers", Arrays.asList("Hub", "Survival"));
        return defaults;
    }

    private void getPlayers(String server) {
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        ByteArrayDataOutput out = ByteStreams.newDataOutput();
        try {
            out.writeUTF("PlayerCount");
            out.writeUTF(server);
            Player carrier = Bukkit.getOnlinePlayers().iterator().next();
            carrier.sendPluginMessage(this.getPlaceholderAPI(), this.CHANNEL, out.toByteArray());
        } catch (Exception ignored) {
        }
    }

    public String onPlaceholderRequest(Player p, String identifier) {
        if (identifier.equalsIgnoreCase("total") || identifier.equalsIgnoreCase("all")) {
            return String.valueOf(this.total);
        }
        if (this.servers.isEmpty()) {
            this.servers.put(identifier, 0);
            return "0";
        }
        for (Map.Entry<String, Integer> entry : this.servers.entrySet()) {
            if (!entry.getKey().equalsIgnoreCase(identifier)) {
                continue;
            }
            return String.valueOf(entry.getValue());
        }
        this.servers.put(identifier, 0);
        return null;
    }

    private void poll() {
        if (this.servers.isEmpty()) {
            this.getPlayers("ALL");
            return;
        }
        for (String server : this.servers.keySet()) {
            this.getPlayers(server);
        }
        this.getPlayers("ALL");
    }

    public void start() {
        Plugin plugin = this.getPlaceholderAPI();
        long period = 20L * (long) this.fetchInterval;

        if (FOLIA) {
            this.foliaTask = FoliaSupport.runAtFixedRate(plugin, t -> this.poll(), 100L, period);
        } else {
            this.bukkitTask = new BukkitRunnable() {
                @Override
                public void run() {
                    RedisBungeeExpansion.this.poll();
                }
            }.runTaskTimer(plugin, 100L, period);
        }
    }

    public void stop() {
        if (this.bukkitTask != null) {
            try {
                this.bukkitTask.cancel();
            } catch (Exception ignored) {
            }
            this.bukkitTask = null;
        }
        if (this.foliaTask != null) {
            try {
                FoliaSupport.cancel(this.foliaTask);
            } catch (Exception ignored) {
            }
            this.foliaTask = null;
        }
    }

    public void clear() {
        this.servers.clear();
        if (this.registered) {
            Bukkit.getMessenger().unregisterOutgoingPluginChannel(this.getPlaceholderAPI(), this.CHANNEL);
            Bukkit.getMessenger().unregisterIncomingPluginChannel(this.getPlaceholderAPI(), this.CHANNEL, this);
            this.registered = false;
        }
    }

    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!channel.equals(this.CHANNEL)) {
            return;
        }
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(message));
        try {
            String subChannel = in.readUTF();
            if (subChannel.equals("PlayerCount")) {
                String server = in.readUTF();
                if (in.available() > 0) {
                    int count = in.readInt();
                    if (server.equals("ALL")) {
                        this.total = count;
                    } else {
                        this.servers.put(server, count);
                    }
                }
            } else if (subChannel.equals("GetServers")) {
                String[] serverList = in.readUTF().split(", ");
                if (serverList.length == 0) {
                    return;
                }
                for (String server : serverList) {
                    if (this.servers.containsKey(server)) {
                        continue;
                    }
                    this.servers.put(server, 0);
                }
            }
        } catch (Exception ignored) {
        }
    }

    private static final class FoliaSupport {

        private FoliaSupport() {
        }

        static Object runAtFixedRate(Plugin plugin, Consumer<Object> task, long delayTicks, long periodTicks) {
            try {
                Method getGlobalRegionScheduler = Bukkit.class.getMethod("getGlobalRegionScheduler");
                Object scheduler = getGlobalRegionScheduler.invoke(null);

                Method runAtFixedRate = scheduler.getClass().getMethod(
                        "runAtFixedRate", Plugin.class, Consumer.class, long.class, long.class);

                long delay = Math.max(1L, delayTicks);
                long period = Math.max(1L, periodTicks);

                return runAtFixedRate.invoke(scheduler, plugin, task, delay, period);
            } catch (Exception e) {
                throw new RuntimeException("Failed to schedule Folia global task", e);
            }
        }

        static void cancel(Object scheduledTask) {
            try {
                Method cancel = scheduledTask.getClass().getMethod("cancel");
                cancel.invoke(scheduledTask);
            } catch (Exception ignored) {
            }
        }
    }
}
