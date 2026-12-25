package me.smp.lust;

import java.util.*;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.command.*;
import org.bukkit.entity.*;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

public class LustPlugin extends JavaPlugin implements Listener, CommandExecutor {

    // ===== SETTINGS =====
    static final double RANGE = 40;
    static final double CHAIN_SPEED = 4;
    static final double CHAIN_DAMAGE = 4;
    static final int COOLDOWN = 100;

    static final int STUN_TICKS = 80;
    static final int STUN_COOLDOWN = 300;

    // ===== LUST DASH =====
    static final int DASH_COOLDOWN = 100;
    static final int DASH_DURATION = 6;
    static final double DASH_SPEED = 2.8;
    static final double DASH_RANGE = 3.2;
    static final double DASH_DAMAGE = 12;

    private final Map<UUID, Long> stunReady = new HashMap<>();
    private final Map<UUID, Stun> stunned = new HashMap<>();

    static class Stun {
        LivingEntity victim;
        Location anchor;
        long until;
    }

    private final Map<UUID, Long> dashReady = new HashMap<>();
    private final Map<UUID, Dash> dashes = new HashMap<>();

    static class Dash {
        Vector direction;
        int remaining;
    }

    static final double BONUS_HEALTH = 10;
    private AttributeModifier hearts;

    private final String CHARGE =
            "minecraft:kinetic_weapon={delay_ticks:8,damage_multiplier:1.2f,"
            + "forward_movement:0.38f,"
            + "damage_conditions:{max_duration_ticks:72000,min_relative_speed:4.6f},"
            + "dismount_conditions:{max_duration_ticks:72000,min_speed:9.0f},"
            + "knockback_conditions:{max_duration_ticks:72000,min_speed:5.1f},"
            + "sound:'minecraft:item.spear.use',hit_sound:'minecraft:item.spear.hit'}";

    private final List<Execution> executions = new ArrayList<>();

    static class Execution {
        Location at;
        int age;
    }

    // ===== SOUL TIE =====
    static final int TIE_COOLDOWN = 0;
    static final double TIE_RANGE = 20;
    static final double TIE_LEASH = 8;
    static final double TIE_REFLECT = 1.0;
    static final double TIE_LIFESTEAL = 0.4;

    private final List<Tie> ties = new ArrayList<>();
    private final Map<UUID, Long> tieReady = new HashMap<>();
    private final Map<UUID, LivingEntity> lastChained = new HashMap<>();
    private final Map<UUID, Long> lastChainedAt = new HashMap<>();
    private boolean reflecting;

    static class Tie {
        Player owner;
        LivingEntity target;
    }

    // ===== BLADE MODE =====
    private final Set<UUID> swordOn = new HashSet<>();
    private AttributeModifier swordDamage, swordSpeed;

    private NamespacedKey key;
    private long tick;

    private final Map<UUID, long[]> ready = new HashMap<>();
    private final List<Chain> chains = new ArrayList<>();

    private final Map<UUID, Long> noFall = new HashMap<>();

    static class Chain {
        Player owner;
        Vector dir;
        Location tip;
        LivingEntity target;
        double travelled;
        int age;
        boolean hooked;
        boolean stun;
    }

    @Override
    public void onEnable() {
        key = new NamespacedKey(this, "lust");

        hearts = new AttributeModifier(new NamespacedKey(this, "hearts"), BONUS_HEALTH,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);
        swordDamage = new AttributeModifier(new NamespacedKey(this, "sword_damage"), 3.0,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);
        swordSpeed = new AttributeModifier(new NamespacedKey(this, "sword_speed"), 0.7304,
                AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);

        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("lust")).setExecutor(this);

        getServer().getScheduler().runTaskTimer(this, this::tickAll, 1L, 1L);
    }

    private void setHearts(Player p, boolean on) {
        AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
        if (max == null) return;
        max.removeModifier(hearts);
        if (on) {
            max.addTransientModifier(hearts);
        } else if (!p.isDead() && p.getHealth() > max.getValue()) {
            p.setHealth(max.getValue());
        }
    }

    private void trueDamage(LivingEntity v, Player by, double amount) {
        v.setNoDamageTicks(0);
        double before = v.getHealth() + v.getAbsorptionAmount();
        v.damage(1, by);
        if (v.isDead()) return;
        double taken = before - (v.getHealth() + v.getAbsorptionAmount());
        if (taken <= 0) return;
        double left = amount - taken;
        if (left <= 0) return;
        double soak = Math.min(v.getAbsorptionAmount(), left);
        v.setAbsorptionAmount(v.getAbsorptionAmount() - soak);
        left -= soak;
        if (v.getHealth() > left) {
            v.setHealth(v.getHealth() - left);
        } else {
            v.setNoDamageTicks(0);
            v.damage(10000, by);
        }
    }

    // ===== ITEM =====

    private ItemStack createSpear() {
        ItemStack item = getServer().getItemFactory().createItemStack(
                "minecraft:netherite_spear[!minecraft:piercing_weapon,"
                + "!minecraft:minimum_attack_charge,"
                + "minecraft:attack_range={min_reach:0f,max_reach:4.5f,hitbox_margin:0.125f,mob_factor:0.5f},"
                + CHARGE + "]"
        );

        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName("§5§lLust");
        meta.setLore(List.of(
                "§8Seven Deadly Sins",
                "§7[Left click] §dStun chain",
                "§7[Right click] §dLust dash",
                "§7[F] §dGrapple chain",
                "§7[Shift + F] §dSoul Tie"
        ));
        meta.setUnbreakable(true);
        meta.setItemModel(new NamespacedKey("lust", "lust"));
        meta.getPersistentDataContainer().set(key, PersistentDataType.BYTE, (byte) 1);
        item.setItemMeta(meta);
        return item;
    }

    private boolean isLust(ItemStack item) {
        return item != null
                && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(key, PersistentDataType.BYTE);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player target = args.length > 0
                ? getServer().getPlayerExact(args[0])
                : (sender instanceof Player p ? p : null);

        if (target == null) {
            sender.sendMessage("§cUsage: /lust <player>");
            return true;
        }
        target.getInventory().addItem(createSpear());
        sender.sendMessage("§5Gave Lust to " + target.getName());
        return true;
    }

    // ===== GRAPPLE / SOUL TIE KEY =====

    @EventHandler
    public void onSwap(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!isLust(p.getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        if (p.getGameMode() == GameMode.SPECTATOR) return;

        if (p.isSneaking()) {
            soulTie(p);
            return;
        }

        long[] cd = ready.computeIfAbsent(p.getUniqueId(), id -> new long[2]);
        int slot = cd[0] <= tick ? 0 : cd[1] <= tick ? 1 : -1;
        if (slot == -1) return;
        cd[slot] = tick + COOLDOWN;

        Chain c = new Chain();
        c.owner = p;
        c.tip = p.getEyeLocation();
        c.dir = c.tip.getDirection().normalize();
        chains.add(c);

        p.getWorld().playSound(p.getLocation(), "minecraft:block.chain.place", 1.5f, 0.6f);
    }

    // ===== LEFT CLICK: STUN CHAIN =====

    @EventHandler
    public void onLeftClick(PlayerInteractEvent e) {
        if (e.getAction() == Action.LEFT_CLICK_AIR || e.getAction() == Action.LEFT_CLICK_BLOCK) {
            stunShot(e.getPlayer());
        }
    }

    @EventHandler
    public void onAttack(PrePlayerAttackEntityEvent e) {
        if (stunned.containsKey(e.getPlayer().getUniqueId())) {
            e.setCancelled(true);
            return;
        }
        stunShot(e.getPlayer());
    }

    private void stunShot(Player p) {
        UUID id = p.getUniqueId();
        if (!isLust(p.getInventory().getItemInMainHand())
                || p.getGameMode() == GameMode.SPECTATOR
                || stunned.containsKey(id)) return;

        long at = stunReady.getOrDefault(id, 0L);
        if (at > tick) return;
        stunReady.put(id, tick + STUN_COOLDOWN);

        Chain c = new Chain();
        c.owner = p;
        c.stun = true;
        c.tip = p.getEyeLocation();
        c.dir = c.tip.getDirection().normalize();
        chains.add(c);

        p.getWorld().playSound(p.getLocation(), "minecraft:block.chain.place", 1.5f, 0.4f);
    }

    // ===== RIGHT CLICK: LUST DASH =====

    @EventHandler
    public void onRightClick(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        if (e.getAction() != Action.RIGHT_CLICK_AIR && e.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (e.getClickedBlock() != null && e.getClickedBlock().getType().isInteractable()) return;
        dash(e.getPlayer());
    }

    private void dash(Player p) {
        UUID id = p.getUniqueId();
        if (!isLust(p.getInventory().getItemInMainHand())
                || p.getGameMode() == GameMode.SPECTATOR
                || p.getGameMode() == GameMode.CREATIVE
                || stunned.containsKey(id)
                || dashes.containsKey(id)
                || dashReady.getOrDefault(id, 0L) > tick) return;

        dashReady.put(id, tick + DASH_COOLDOWN);

        Dash d = new Dash();
        d.direction = p.getEyeLocation().getDirection().normalize();
        d.remaining = DASH_DURATION;
        dashes.put(id, d);

        p.setVelocity(d.direction.clone().multiply(DASH_SPEED));
        p.getWorld().playSound(p.getLocation(), "minecraft:item.trident.riptide_3", 1.5f, 0.8f);
        p.getWorld().spawnParticle(Particle.REVERSE_PORTAL, p.getLocation().add(0, 1, 0), 80, 0.5, 0.7, 0.5, 0.2);
    }

    private void tickDash(Player p) {
        UUID id = p.getUniqueId();
        Dash d = dashes.get(id);
        if (d == null) return;

        if (!p.isValid() || p.isDead()
                || p.getGameMode() == GameMode.SPECTATOR
                || d.remaining <= 0) {
            dashes.remove(id);
            return;
        }

        d.remaining--;

        Location eye = p.getEyeLocation();

        RayTraceResult block = p.getWorld().rayTraceBlocks(eye, d.direction, DASH_RANGE, FluidCollisionMode.NEVER, true);

        RayTraceResult entity = p.getWorld().rayTraceEntities(eye, d.direction, DASH_RANGE, 0.8,
                en -> en instanceof LivingEntity
                        && en != p
                        && !(en instanceof ArmorStand)
                        && !(en instanceof Player other && other.getGameMode() == GameMode.SPECTATOR));

        double blockDistance = block == null ? Double.MAX_VALUE : block.getHitPosition().distance(eye.toVector());
        double entityDistance = entity == null ? Double.MAX_VALUE : entity.getHitPosition().distance(eye.toVector());

        if (entity != null && entityDistance <= blockDistance) {
            LivingEntity victim = (LivingEntity) entity.getHitEntity();

            trueDamage(victim, p, DASH_DAMAGE);

            Vector knockback = d.direction.clone().multiply(1.5);
            knockback.setY(0.35);
            victim.setVelocity(knockback);

            Location hit = victim.getLocation().add(0, 1, 0);
            p.getWorld().spawnParticle(Particle.EXPLOSION, hit, 3, 0.3, 0.3, 0.3, 0);
            p.getWorld().spawnParticle(Particle.DUST, hit, 50, 0.5, 0.7, 0.5, 0, GLOW);
            p.getWorld().playSound(hit, "minecraft:item.trident.hit", 2f, 0.5f);

            dashes.remove(id);
            p.setVelocity(d.direction.clone().multiply(0.25));
            return;
        }

        if (block != null) {
            dashes.remove(id);
            p.setVelocity(new Vector(0, p.getVelocity().getY(), 0));
            return;
        }

        p.setVelocity(d.direction.clone().multiply(DASH_SPEED));
        dust(p.getLocation(), 5, 0.3);
    }

    // ===== STUN =====

    private void hold(LivingEntity victim, int ticks) {
        Stun s = new Stun();
        s.victim = victim;
        s.anchor = victim.getLocation();
        s.until = tick + ticks;
        stunned.put(victim.getUniqueId(), s);

        victim.leaveVehicle();
        victim.setGliding(false);

        if (victim instanceof Player v) {
            v.setCooldown(Material.ENDER_PEARL, ticks);
            v.setCooldown(Material.CHORUS_FRUIT, ticks);
            v.setCooldown(Material.WIND_CHARGE, ticks);
            v.sendActionBar("§5§lCHAINED BY LUST");
        }

        victim.getWorld().playSound(s.anchor, "minecraft:block.anvil.land", 0.8f, 0.6f);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent e) {
        if (!stunned.containsKey(e.getPlayer().getUniqueId())) return;

        Location from = e.getFrom();
        Location to = e.getTo();

        if (to.getX() == from.getX() && to.getZ() == from.getZ() && to.getY() <= from.getY()) return;

        Location fixed = to.clone();
        fixed.setX(from.getX());
        fixed.setZ(from.getZ());
        fixed.setY(Math.min(from.getY(), to.getY()));
        e.setTo(fixed);
    }

    private boolean tickStun(Stun s) {
        LivingEntity v = s.victim;

        if (tick >= s.until || !v.isValid() || v.isDead() || v.getWorld() != s.anchor.getWorld()) return false;

        v.setVelocity(new Vector(0, -0.6, 0));

        if (!(v instanceof Player)) {
            Location back = v.getLocation();
            back.setX(s.anchor.getX());
            back.setZ(s.anchor.getZ());
            v.teleport(back);
        }

        if (tick % 2 == 0) {
            Location body = v.getLocation().add(0, 1, 0);
            for (int i = 0; i < 4; i++) {
                double a = Math.PI / 4 + Math.PI / 2 * i;
                draw(v.getLocation().add(Math.cos(a) * 2, 0.05, Math.sin(a) * 2), body);
            }
        }
        return true;
    }

    // ===== DROP =====

    @EventHandler
    public void onDrop(PlayerDropItemEvent e) {
        if (e.getPlayer().isHandRaised() && isLust(e.getItemDrop().getItemStack())) {
            e.setCancelled(true);
        }
    }

    // ===== FALL DAMAGE =====

    @EventHandler
    public void onDamage(EntityDamageEvent e) {
        if (e.getCause() == EntityDamageEvent.DamageCause.FALL
                && noFall.containsKey(e.getEntity().getUniqueId())) {
            e.setCancelled(true);
        }
    }

    // ===== QUIT CLEANUP =====

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        Player p = e.getPlayer();
        UUID id = p.getUniqueId();

        dashes.remove(id);
        dashReady.remove(id);

        swordOn.remove(id);
        setSword(p, false);

        ties.removeIf(t -> t.owner == p || t.target == p);
        chains.removeIf(c -> c.owner.getUniqueId().equals(id));

        noFall.remove(id);
        stunned.remove(id);

        setHearts(p, false);
    }

    @Override
    public void onDisable() {
        for (Player p : getServer().getOnlinePlayers()) {
            setSword(p, false);
            setHearts(p, false);
        }
    }

    // ===== SOUL TIE =====

    private void remember(Player p, LivingEntity victim) {
        lastChained.put(p.getUniqueId(), victim);
        lastChainedAt.put(p.getUniqueId(), tick);
    }

    private void soulTie(Player p) {
        UUID id = p.getUniqueId();

        if (ties.removeIf(t -> t.owner == p)) {
            tieReady.put(id, tick + TIE_COOLDOWN);
            p.getWorld().playSound(p.getLocation(), "minecraft:block.chain.break", 1.5f, 0.6f);
            return;
        }

        if (stunned.containsKey(id) || tieReady.getOrDefault(id, 0L) > tick) return;

        World w = p.getWorld();
        Location eye = p.getEyeLocation();
        Vector dir = eye.getDirection().normalize();

        RayTraceResult ent = w.rayTraceEntities(eye, dir, TIE_RANGE, 0.8,
                en -> en instanceof LivingEntity
                        && !(en instanceof ArmorStand)
                        && en != p
                        && !(en instanceof Player o && o.getGameMode() == GameMode.SPECTATOR));

        RayTraceResult block = w.rayTraceBlocks(eye, dir, TIE_RANGE, FluidCollisionMode.NEVER, true);

        LivingEntity target = null;

        if (ent != null && (block == null
                || ent.getHitPosition().distance(eye.toVector()) < block.getHitPosition().distance(eye.toVector()))) {
            target = (LivingEntity) ent.getHitEntity();
        } else if (tick - lastChainedAt.getOrDefault(id, -1000L) <= 200) {
            target = lastChained.get(id);
        }

        if (target == null
                || !target.isValid()
                || target.isDead()
                || target.getWorld() != w
                || target.getLocation().distance(p.getLocation()) > 30) return;

        Tie t = new Tie();
        t.owner = p;
        t.target = target;
        ties.add(t);

        tieReady.put(id, tick + TIE_COOLDOWN);

        w.playSound(target.getLocation(), "minecraft:entity.evoker.cast_spell", 1.5f, 0.7f);
        w.spawnParticle(Particle.HEART, target.getLocation().add(0, 2.2, 0), 8, 0.4, 0.3, 0.4, 0);

        if (target instanceof Player v) {
            v.sendActionBar("§d§lYOUR SOUL IS TIED TO " + p.getName());
        }
    }

    private boolean tickTie(Tie t) {
        Player p = t.owner;
        LivingEntity v = t.target;

        if (!p.isValid() || p.isDead() || !v.isValid() || v.isDead() || p.getWorld() != v.getWorld()) return false;

        Location a = p.getLocation().add(0, 1, 0);
        Location b = v.getLocation().add(0, 1, 0);

        if (a.distance(b) > TIE_LEASH) {
            Vector pull = a.toVector().subtract(b.toVector()).normalize().multiply(0.8);
            pull.setY(pull.getY() + 0.15);
            v.setVelocity(pull);
        }

        if (tick % 3 == 0) draw(a, b);

        if (tick % 10 == 0) {
            p.getWorld().spawnParticle(Particle.HEART, v.getLocation().add(0, 2.3, 0), 1, 0, 0, 0, 0);
        }
        return true;
    }

    private void heal(Player p, double amount) {
        if (p.isDead()) return;
        p.setHealth(Math.min(p.getMaxHealth(), p.getHealth() + amount));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTiedHit(EntityDamageByEntityEvent e) {
        if (reflecting) return;

        Entity attacker = e.getDamager();

        if (attacker instanceof Projectile pr && pr.getShooter() instanceof Entity shooter) {
            attacker = shooter;
        }

        for (Tie t : ties) {
            if (attacker == t.target && e.getEntity() == t.owner) {
                double amount = e.getFinalDamage() * TIE_REFLECT;
                if (amount <= 0) continue;

                getServer().getScheduler().runTaskLater(this, () -> {
                    if (t.target.isDead() || !t.target.isValid()) return;
                    reflecting = true;
                    try {
                        trueDamage(t.target, t.owner, amount);
                    } finally {
                        reflecting = false;
                    }
                }, 1L);

            } else if (attacker == t.owner && e.getEntity() == t.target) {
                heal(t.owner, e.getFinalDamage() * TIE_LIFESTEAL);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTiedHeal(EntityRegainHealthEvent e) {
        for (Tie t : ties) {
            if (e.getEntity() == t.target) {
                heal(t.owner, e.getAmount());
            }
        }
    }

    // ===== SWORD / BLADE MODE =====

    private void setSword(Player p, boolean on) {
        AttributeInstance damage = p.getAttribute(Attribute.ATTACK_DAMAGE);
        AttributeInstance speed = p.getAttribute(Attribute.ATTACK_SPEED);
        if (damage == null || speed == null) return;

        damage.removeModifier(swordDamage);
        speed.removeModifier(swordSpeed);

        if (on) {
            damage.addTransientModifier(swordDamage);
            speed.addTransientModifier(swordSpeed);
        }
    }

    // ===== KILL EFFECT =====

    @EventHandler
    public void onKill(PlayerDeathEvent e) {
        Player killer = e.getEntity().getKiller();
        if (killer == null || killer == e.getEntity()) return;

        if (!isLust(killer.getInventory().getItemInMainHand())
                && !isLust(killer.getInventory().getItemInOffHand())) return;

        Execution x = new Execution();
        x.at = e.getEntity().getLocation();
        executions.add(x);

        x.at.getWorld().playSound(x.at, "minecraft:entity.wither.spawn", 0.7f, 1.4f);
    }

    private boolean tickExecution(Execution x) {
        World w = x.at.getWorld();
        x.age++;

        if (x.age < 30) {
            Location soul = x.at.clone().add(0, 3.5 * (1 - x.age / 30.0), 0);

            for (int i = 0; i < 6; i++) {
                double a = Math.PI / 3 * i;
                draw(x.at.clone().add(Math.cos(a) * 3, 0.05, Math.sin(a) * 3), soul);
            }

            w.spawnParticle(Particle.DUST, soul, 25, 0.25, 0.35, 0.25, 0, GLOW);

            if (x.age % 6 == 0) {
                w.playSound(x.at, "minecraft:block.chain.place", 2f, 0.5f);
            }
            return true;
        }

        w.spawnParticle(Particle.EXPLOSION, x.at.clone().add(0, 0.5, 0), 8, 1.2, 0.5, 1.2, 0);
        w.spawnParticle(Particle.REVERSE_PORTAL, x.at.clone().add(0, 0.5, 0), 300, 0.3, 0.3, 0.3, 0.8);

        for (double y = 0; y < 14; y += 0.25) {
            w.spawnParticle(Particle.DUST, x.at.clone().add(0, y, 0), 4, 0.15, 0.1, 0.15, 0,
                    y % 1 < 0.5 ? PURPLE : GLOW);
        }

        for (int i = 0; i < 60; i++) {
            double a = Math.PI * 2 * i / 60;
            w.spawnParticle(Particle.DUST, x.at.clone().add(Math.cos(a) * 4, 0.2, Math.sin(a) * 4),
                    2, 0.1, 0, 0.1, 0, PURPLE);
        }

        w.playSound(x.at, "minecraft:entity.generic.explode", 1.5f, 0.6f);
        return false;
    }

    // ===== MAIN LOOP =====

    private void tickAll() {
        tick++;

        for (Chain c : new ArrayList<>(chains)) {
            if (chains.contains(c) && !tickChain(c)) {
                chains.remove(c);
            }
        }

        stunned.values().removeIf(s -> !tickStun(s));
        executions.removeIf(x -> !tickExecution(x));
        ties.removeIf(t -> !tickTie(t));

        for (Player p : getServer().getOnlinePlayers()) {
            UUID id = p.getUniqueId();

            tickDash(p);

            boolean blade = !p.isDead()
                    && isLust(p.getInventory().getItemInMainHand())
                    && stunReady.getOrDefault(id, 0L) > tick;

            if (blade && swordOn.add(id)) {
                setSword(p, true);
            } else if (!blade && swordOn.remove(id)) {
                setSword(p, false);
            }

            boolean holding = p.getGameMode() != GameMode.SPECTATOR
                    && !p.isDead()
                    && (isLust(p.getInventory().getItemInMainHand())
                    || isLust(p.getInventory().getItemInOffHand()));

            if (!holding) {
                dashes.remove(id);
                if (swordOn.remove(id)) {
                    setSword(p, false);
                }
                continue;
            }

            if (tick % 10 == 0) {
                p.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 30, 1));
                p.addPotionEffect(new PotionEffect(PotionEffectType.STRENGTH, 30, 0));
            }

            if (tick % 2 == 0) aura(p);
            if (tick % 5 == 0) hud(p);
        }

        noFall.values().removeIf(until -> until < tick);
    }

    // ===== CHAIN PROJECTILE =====

    private boolean tickChain(Chain c) {
        Player p = c.owner;

        if (!p.isValid() || p.isDead() || p.getWorld() != c.tip.getWorld()) return false;

        Location hand = p.getLocation().add(0, 1.1, 0);

        if (!c.hooked) {
            World w = p.getWorld();

            RayTraceResult block = w.rayTraceBlocks(c.tip, c.dir, CHAIN_SPEED, FluidCollisionMode.NEVER, true);

            RayTraceResult ent = w.rayTraceEntities(c.tip, c.dir, CHAIN_SPEED, 0.5,
                    en -> en instanceof LivingEntity
                            && !(en instanceof ArmorStand)
                            && en != p
                            && !(en instanceof Player o && o.getGameMode() == GameMode.SPECTATOR));

            double blockDist = block == null ? Double.MAX_VALUE : block.getHitPosition().distance(c.tip.toVector());
            double entDist = ent == null ? Double.MAX_VALUE : ent.getHitPosition().distance(c.tip.toVector());

            if (c.stun && ent != null && entDist <= blockDist) {
                LivingEntity caught = (LivingEntity) ent.getHitEntity();
                trueDamage(caught, p, CHAIN_DAMAGE);
                remember(p, caught);
                if (!caught.isDead()) {
                    hold(caught, STUN_TICKS);
                }
                return false;
            }

            if (c.stun && block != null) return false;

            if (ent != null && entDist <= blockDist) {
                c.target = (LivingEntity) ent.getHitEntity();
                c.hooked = true;
                c.tip = c.target.getLocation();

                stunned.remove(c.target.getUniqueId());

                trueDamage(c.target, p, CHAIN_DAMAGE);
                remember(p, c.target);

                w.playSound(c.tip, "minecraft:item.trident.hit", 1.5f, 0.7f);

            } else if (block != null) {
                Vector hit = block.getHitPosition();
                c.tip.add(hit.clone().subtract(c.tip.toVector()));
                c.hooked = true;
                w.playSound(c.tip, "minecraft:block.chain.hit", 1.5f, 0.6f);

            } else {
                c.tip.add(c.dir.clone().multiply(CHAIN_SPEED));
                c.travelled += CHAIN_SPEED;
                if (c.travelled >= RANGE) return false;
            }

            draw(hand, c.tip);
            return true;
        }

        if (++c.age > 30) return false;

        if (c.target != null) {
            if (!c.target.isValid() || c.target.isDead() || c.target.getWorld() != p.getWorld()) return false;

            Location t = c.target.getLocation().add(0, 1, 0);
            draw(hand, t);

            Vector to = hand.toVector().subtract(t.toVector());
            double dist = to.length();
            if (dist < 2.5) return false;

            Vector v = to.normalize().multiply(Math.min(1.6, 0.4 + dist * 0.12));
            v.setY(v.getY() + 0.1);
            c.target.setVelocity(v);

        } else {
            draw(hand, c.tip);

            Vector to = c.tip.toVector().subtract(hand.toVector());
            double dist = to.length();

            noFall.put(p.getUniqueId(), tick + 100);

            if (dist < 2) {
                p.setVelocity(new Vector(0, 0.45, 0));
                return false;
            }

            Vector v = to.normalize().multiply(Math.min(1.8, 0.5 + dist * 0.12));
            v.setY(v.getY() + 0.08);
            p.setVelocity(v);
        }

        return true;
    }

    // ===== VISUALS =====

    private static final Particle.DustOptions PURPLE = new Particle.DustOptions(Color.fromRGB(150, 20, 220), 1.1f);
    private static final Particle.DustOptions DARK = new Particle.DustOptions(Color.fromRGB(35, 0, 55), 1.3f);
    private static final Particle.DustOptions GLOW = new Particle.DustOptions(Color.fromRGB(215, 110, 255), 0.9f);

    private void dust(Location l, int count, double spread) {
        l.getWorld().spawnParticle(Particle.DUST, l, count, spread, spread, spread, 0, DARK);
    }

    private void draw(Location from, Location to) {
        Vector step = to.toVector().subtract(from.toVector());
        double len = step.length();
        if (len < 0.3) return;

        step.normalize().multiply(0.25);
        Location l = from.clone();
        World w = from.getWorld();

        for (int i = 0; i < len / 0.25; i++) {
            w.spawnParticle(Particle.DUST, l, 1, 0, 0, 0, 0, (i / 2) % 2 == 0 ? DARK : PURPLE);
            l.add(step);
        }

        w.spawnParticle(Particle.DUST, to, 8, 0.15, 0.15, 0.15, 0, PURPLE);
    }

    private void aura(Player p) {
        Location base = p.getLocation();
        World w = p.getWorld();
        double spin = tick * 0.08;

        // Outer rune circle
        for (int i = 0; i < 28; i++) {
            double a = Math.PI * 2 * i / 28 - spin;
            w.spawnParticle(Particle.DUST, base.clone().add(Math.cos(a) * 1.6, 0.08, Math.sin(a) * 1.6),
                    1, 0, 0, 0, 0, PURPLE);
        }

        // Five-point star
        for (int i = 0; i < 5; i++) {
            double a = spin + Math.PI * 2 * i / 5;
            double b = spin + Math.PI * 2 * (i + 2) / 5;

            for (double f = 0; f < 1; f += 0.125) {
                w.spawnParticle(Particle.DUST,
                        base.clone().add(
                                (Math.cos(a) + (Math.cos(b) - Math.cos(a)) * f) * 1.55,
                                0.08,
                                (Math.sin(a) + (Math.sin(b) - Math.sin(a)) * f) * 1.55),
                        1, 0, 0, 0, 0, DARK);
            }
        }

        // Halo
        for (int i = 0; i < 14; i++) {
            double a = Math.PI * 2 * i / 14 + spin;
            w.spawnParticle(Particle.DUST, base.clone().add(Math.cos(a) * 0.4, 2.3, Math.sin(a) * 0.4),
                    1, 0, 0, 0, 0, GLOW);
        }

        // Orbiting orbs
        for (int i = 0; i < 2; i++) {
            double a = tick * 0.25 + Math.PI * i;
            double y = 0.9 + Math.sin(tick * 0.1 + Math.PI * i) * 0.7;
            w.spawnParticle(Particle.DUST, base.clone().add(Math.cos(a) * 1.1, y, Math.sin(a) * 1.1),
                    4, 0.05, 0.05, 0.05, 0, GLOW);
        }

        w.spawnParticle(Particle.REVERSE_PORTAL, base.clone().add(0, 0.1, 0), 4, 0.5, 0.05, 0.5, 0.02);

        if (tick % 6 == 0) {
            w.spawnParticle(Particle.WITCH, base.clone().add(0, 1, 0), 3, 0.5, 0.6, 0.5, 0);
        }
    }

    private void burst(Player p) {
        Location at = p.getLocation().add(0, 1, 0);
        World w = p.getWorld();

        w.spawnParticle(Particle.REVERSE_PORTAL, at, 150, 0.2, 0.4, 0.2, 0.25);
        w.spawnParticle(Particle.WITCH, at, 40, 0.8, 0.8, 0.8, 0);
        w.playSound(at, "minecraft:entity.evoker.prepare_attack", 0.8f, 0.7f);
    }

    // ===== ACTION BAR =====

    private void hud(Player p) {
        UUID id = p.getUniqueId();
        long[] cd = ready.getOrDefault(id, new long[2]);

        String dashText = dashes.containsKey(id)
                ? "§dDASHING"
                : timer(dashReady.getOrDefault(id, 0L));

        p.sendActionBar(
                "§5Chains " + timer(cd[0]) + " " + timer(cd[1])
                + " §8| §5Stun " + timer(stunReady.getOrDefault(id, 0L))
                + " §8| §5Tie "
                + (ties.stream().anyMatch(t -> t.owner == p) ? "§dON" : timer(tieReady.getOrDefault(id, 0L)))
                + " §8| §5Dash " + dashText
                + (swordOn.contains(id) ? " §8| §dBLADE" : "")
        );
    }

    private String timer(long readyAt) {
        return readyAt <= tick ? "§a✔" : "§c" + (readyAt - tick + 19) / 20 + "s";
    }
}
