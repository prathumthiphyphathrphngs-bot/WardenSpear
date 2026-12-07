package me.example.wardenspear;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.*;

public class WardenSpearPlugin extends JavaPlugin implements Listener, CommandExecutor {

    private NamespacedKey key;
    private NamespacedKey recipeKey;
    private boolean crafted = false; // true once the spear has been crafted (server-wide, saved in config.yml)
    private final Set<UUID> charging = new HashSet<>();
    private final Set<UUID> boomCharging = new HashSet<>();
    private final Map<UUID, Long> boomCooldown = new HashMap<>();
    private final Map<UUID, Long> dashCooldown = new HashMap<>();

    // ---- Tunable values (20 ticks = 1 second) ----
    private static final int CHARGE_TICKS = 60;          // dash charge: 3 s
    private static final long DASH_CD_MS = 10_000;       // dash cooldown: 10 s
    private static final double DASH_POWER = 2.0;
    private static final int BOOM_CHARGE_TICKS = 40;     // sonic boom charge: 2 s
    private static final long BOOM_CD_MS = 20_000;       // sonic boom cooldown: 20 s
    private static final double BOOM_RANGE = 15;
    private static final double BOOM_DAMAGE = 10;

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "warden_spear");
        recipeKey = new NamespacedKey(this, "warden_spear_recipe");
        Bukkit.getPluginManager().registerEvents(this, this);
        getCommand("wardenspear").setExecutor(this);
        crafted = getConfig().getBoolean("crafted", false);
        if (!crafted) registerRecipe();
    }

    @Override
    public void onDisable() {
        Bukkit.removeRecipe(recipeKey);
    }

    /* ---------- Crafting recipe ----------
     * Full 3x3 crafting table layout:
     *   [Echo Shard]      [Netherite Ingot]  [Echo Shard]
     *   [Netherite Spear] [Netherite Block]  [Mace]
     *   [Echo Shard]      [Netherite Ingot]  [Echo Shard]
     */
    private void registerRecipe() {
        Material spear = Material.matchMaterial("NETHERITE_SPEAR");
        if (spear == null) spear = Material.TRIDENT; // fallback for versions without spears

        ShapedRecipe recipe = new ShapedRecipe(recipeKey, createSpear());
        recipe.shape("ENE", "SBM", "ENE");
        recipe.setIngredient('E', Material.ECHO_SHARD);
        recipe.setIngredient('N', Material.NETHERITE_INGOT);
        recipe.setIngredient('S', spear);
        recipe.setIngredient('B', Material.NETHERITE_BLOCK);
        recipe.setIngredient('M', Material.MACE);
        Bukkit.removeRecipe(recipeKey);
        Bukkit.addRecipe(recipe);
    }

    // Show the recipe in the recipe book when a player joins
    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        if (!crafted) e.getPlayer().discoverRecipe(recipeKey);
    }

    /* ---------- Only one Warden Spear can ever be crafted ---------- */
    private boolean isOurRecipe(Recipe r) {
        return r instanceof Keyed k && k.getKey().equals(recipeKey);
    }

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent e) {
        if (crafted && isOurRecipe(e.getRecipe())) {
            e.getInventory().setResult(null);
        }
    }

    @EventHandler
    public void onCraft(CraftItemEvent e) {
        if (!isOurRecipe(e.getRecipe())) return;
        if (crafted) {
            e.setCancelled(true);
            return;
        }
        crafted = true;
        getConfig().set("crafted", true);
        saveConfig();
        Bukkit.getScheduler().runTask(this, () -> Bukkit.removeRecipe(recipeKey));
        Bukkit.broadcast(Component.text(
                e.getWhoClicked().getName() + " crafted the Warden Spear! It can never be crafted again.",
                NamedTextColor.DARK_AQUA));
    }

    /* ---------- Item ---------- */
    private ItemStack createSpear() {
        Material mat = Material.matchMaterial("NETHERITE_SPEAR");
        if (mat == null) mat = Material.TRIDENT; // fallback for versions without spears
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text("Warden Spear", NamedTextColor.DARK_AQUA)
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(List.of(
                Component.text("Hold Right Click: Ender Dash", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false),
                Component.text("Left Click: Sonic Boom", NamedTextColor.GRAY)
                        .decoration(TextDecoration.ITALIC, false)));
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isWardenSpear(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    @Override
    public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (s instanceof Player p) {
            p.getInventory().addItem(createSpear());
            p.sendMessage(Component.text("You received the Warden Spear.", NamedTextColor.AQUA));
        } else {
            s.sendMessage("This command can only be used by players.");
        }
        return true;
    }

    /* ---------- Input ---------- */
    @EventHandler
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (!isWardenSpear(p.getInventory().getItemInMainHand())) return;

        Action act = e.getAction();
        if (act == Action.RIGHT_CLICK_AIR || act == Action.RIGHT_CLICK_BLOCK) {
            startCharge(p);
        } else if (act == Action.LEFT_CLICK_AIR || act == Action.LEFT_CLICK_BLOCK) {
            startBoomCharge(p);
        }
    }

    private Component bar(String label, int ticks, int max, NamedTextColor color) {
        int filled = Math.min(20, (int) ((ticks / (double) max) * 20));
        return Component.text(label + " ", color)
                .append(Component.text("█".repeat(filled), NamedTextColor.DARK_AQUA))
                .append(Component.text("█".repeat(20 - filled), NamedTextColor.DARK_GRAY));
    }

    /* ---------- Dash (hold right click) ---------- */
    private void startCharge(Player p) {
        UUID id = p.getUniqueId();
        if (charging.contains(id)) return;

        long now = System.currentTimeMillis();
        long cdEnd = dashCooldown.getOrDefault(id, 0L);
        if (cdEnd > now) {
            p.sendActionBar(Component.text(
                    String.format("Dash cooldown: %.1fs", (cdEnd - now) / 1000.0), NamedTextColor.RED));
            return;
        }

        charging.add(id);
        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                if (!p.isOnline() || !p.isHandRaised()
                        || !isWardenSpear(p.getInventory().getItemInMainHand())) {
                    charging.remove(id);
                    cancel();
                    return;
                }
                ticks++;
                p.getWorld().spawnParticle(Particle.SCULK_SOUL,
                        p.getLocation().add(0, 1, 0), 2, 0.3, 0.5, 0.3, 0.01);
                p.sendActionBar(bar("Dash", ticks, CHARGE_TICKS, NamedTextColor.AQUA));

                if (ticks % 20 == 0) {
                    p.getWorld().playSound(p.getLocation(),
                            Sound.BLOCK_SCULK_SENSOR_CLICKING, 1f, 1f + ticks / 60f);
                }

                if (ticks >= CHARGE_TICKS) {
                    dash(p);
                    dashCooldown.put(id, System.currentTimeMillis() + DASH_CD_MS);
                    charging.remove(id);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void dash(Player p) {
        Vector dir = p.getLocation().getDirection().normalize();
        Vector vel = dir.clone().multiply(DASH_POWER);
        vel.setY(Math.max(vel.getY(), 0.2));
        p.setVelocity(vel);

        World w = p.getWorld();
        w.playSound(p.getLocation(), Sound.ITEM_TRIDENT_RIPTIDE_3, 1f, 1f);
        w.playSound(p.getLocation(), Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 1.2f);
        w.spawnParticle(Particle.SONIC_BOOM, p.getLocation().add(0, 1, 0), 1);
        w.spawnParticle(Particle.PORTAL, p.getLocation().add(0, 1, 0), 80, 0.5, 1, 0.5, 1.0);

        new BukkitRunnable() {
            int t = 0;
            final Set<UUID> hit = new HashSet<>();

            @Override
            public void run() {
                if (t++ > 10 || !p.isOnline()) {
                    if (p.isOnline()) {
                        Location end = p.getLocation().add(0, 1, 0);
                        p.getWorld().playSound(end, Sound.ENTITY_ENDERMAN_TELEPORT, 1f, 0.8f);
                        p.getWorld().spawnParticle(Particle.REVERSE_PORTAL, end, 60, 0.4, 0.8, 0.4, 0.2);
                    }
                    cancel();
                    return;
                }

                Location loc = p.getLocation().add(0, 1, 0);
                p.getWorld().spawnParticle(Particle.PORTAL, loc, 25, 0.3, 0.6, 0.3, 0.5);
                p.getWorld().spawnParticle(Particle.REVERSE_PORTAL, loc, 10, 0.2, 0.4, 0.2, 0.05);

                for (Entity en : p.getNearbyEntities(1.5, 1.5, 1.5)) {
                    if (en instanceof LivingEntity le && hit.add(le.getUniqueId())) {
                        le.damage(6, p);
                    }
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    /* ---------- Sonic Boom (left click) ---------- */
    private void startBoomCharge(Player p) {
        UUID id = p.getUniqueId();
        if (boomCharging.contains(id)) return;

        long now = System.currentTimeMillis();
        long cdEnd = boomCooldown.getOrDefault(id, 0L);
        if (cdEnd > now) {
            p.sendActionBar(Component.text(
                    String.format("Sonic Boom cooldown: %.1fs", (cdEnd - now) / 1000.0),
                    NamedTextColor.RED));
            return;
        }

        boomCharging.add(id);
        new BukkitRunnable() {
            int ticks = 0;

            @Override
            public void run() {
                if (!p.isOnline() || !isWardenSpear(p.getInventory().getItemInMainHand())) {
                    boomCharging.remove(id);
                    cancel();
                    return;
                }
                ticks++;
                p.sendActionBar(bar("Sonic Boom", ticks, BOOM_CHARGE_TICKS, NamedTextColor.AQUA));

                p.getWorld().spawnParticle(Particle.SCULK_CHARGE_POP,
                        p.getEyeLocation().add(p.getEyeLocation().getDirection()), 2, 0.2, 0.2, 0.2, 0.01);

                if (ticks == 1) {
                    p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WARDEN_SONIC_CHARGE, 1.5f, 1f);
                }

                if (ticks >= BOOM_CHARGE_TICKS) {
                    fireBoom(p);
                    boomCooldown.put(id, System.currentTimeMillis() + BOOM_CD_MS);
                    boomCharging.remove(id);
                    cancel();
                }
            }
        }.runTaskTimer(this, 0L, 1L);
    }

    private void fireBoom(Player p) {
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();
        World w = p.getWorld();

        w.playSound(eye, Sound.ENTITY_WARDEN_SONIC_BOOM, 1.5f, 1f);

        RayTraceResult blockHit = w.rayTraceBlocks(eye, dir, BOOM_RANGE, FluidCollisionMode.NEVER, true);
        double dist = blockHit != null
                ? blockHit.getHitPosition().distance(eye.toVector()) : BOOM_RANGE;

        for (double d = 1; d < dist; d += 1) {
            w.spawnParticle(Particle.SONIC_BOOM, eye.clone().add(dir.clone().multiply(d)), 1, 0, 0, 0, 0);
        }

        DamageSource source = DamageSource.builder(DamageType.SONIC_BOOM)
                .withCausingEntity(p).withDirectEntity(p).build();

        for (Entity en : w.getNearbyEntities(eye, dist, dist, dist)) {
            if (!(en instanceof LivingEntity le) || le.equals(p)) continue;
            RayTraceResult r = le.getBoundingBox().expand(0.3).rayTrace(eye.toVector(), dir, dist);
            if (r == null) continue;
            le.damage(BOOM_DAMAGE, source);
            le.setVelocity(dir.clone().multiply(2.5).setY(0.5));
        }
    }
}
