package id.tridente;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;

import java.io.File;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

public final class TridenteSoul extends JavaPlugin implements Listener {

    enum Soul {
        DETERMINATION("Determination", 5, 600, Color.RED, '\uE001'),
        BRAVERY("Bravery", 16, 45, Color.ORANGE, '\uE002'),
        JUSTICE("Justice", 16, 45, Color.YELLOW, '\uE003'),
        KINDNESS("Kindness", 16, 60, Color.LIME, '\uE004'),
        PATIENCE("Patience", 16, 60, Color.AQUA, '\uE005'),
        INTEGRITY("Integrity", 16, 30, Color.BLUE, '\uE006'),
        PERSEVERANCE("Perseverance", 15, 60, Color.PURPLE, '\uE007');

        final String title; final int weight, cooldown; final Color color; final char glyph;
        Soul(String t, int w, int cd, Color c, char g) { title = t; weight = w; cooldown = cd; color = c; glyph = g; }
    }

    private File file;
    private FileConfiguration data;
    private NamespacedKey itemKey;
    private final Map<UUID, Long> sneakSince = new HashMap<>();
    private final Map<UUID, Location> lastSeen = new HashMap<>();
    private final Map<String, Long> killTimes = new HashMap<>();
    private final Set<Block> webs = new HashSet<>();
    private final Set<UUID> rolling = new HashSet<>();

    @Override
    public void onEnable() {
        getDataFolder().mkdirs();
        file = new File(getDataFolder(), "data.yml");
        File old = new File(getDataFolder().getParentFile(), "TridenteSoul/data.yml");
        if (!file.exists() && old.exists()) {
            try { java.nio.file.Files.copy(old.toPath(), file.toPath()); }
            catch (java.io.IOException ex) { getLogger().severe("Data lama gagal disalin: " + ex.getMessage()); }
        }
        data = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file);
        itemKey = new NamespacedKey("tridentesoul", "item"); // item lama tetap dikenali
        addRecipes();
        addWeapons();
        getConfig().addDefault("hancurkan-blok", true);
        getConfig().options().copyDefaults(true);
        saveConfig();
        Bukkit.getScheduler().runTaskTimer(this, this::hud, 10, 10);
        Bukkit.getScheduler().runTaskTimer(this, this::downTick, 2, 2);
        getServer().getPluginManager().registerEvents(this, this);
        Bukkit.getScheduler().runTaskTimer(this, this::passives, 20, 20);
        Bukkit.getScheduler().runTaskTimer(this, this::mercyTick, 1200, 1200);
        Bukkit.getScheduler().runTaskTimer(this, this::save, 6000, 6000);
        Bukkit.getOnlinePlayers().forEach(this::refresh);
    }

    @Override
    public void onDisable() {
        new ArrayList<>(downed.keySet()).forEach(u -> { Player p = Bukkit.getPlayer(u); if (p != null) standUp(p); });
        webs.forEach(b -> { if (b.getType() == Material.COBWEB) b.setType(Material.AIR); });
        save();
    }

    private void save() {
        try { data.save(file); } catch (Exception e) { getLogger().severe("Gagal menyimpan: " + e.getMessage()); }
    }

    // ---------- data ----------
    private String path(Player p, String k) { return p.getUniqueId() + "." + k; }
    private int num(Player p, String k) { return data.getInt(path(p, k)); }
    private void set(Player p, String k, Object v) { data.set(path(p, k), v); }
    private Soul soul(Player p) {
        String s = data.getString(path(p, "soul"));
        return s == null ? null : Soul.valueOf(s);
    }
    private boolean active(Player p) { return soul(p) != null && num(p, "cracks") < 3; }
    private boolean awakened(Player p) { return data.getBoolean(path(p, "awakened")); }
    private boolean friend(Player owner, Player other) {
        return data.getStringList(path(owner, "friends")).contains(other.getUniqueId().toString());
    }
    private long left(Player p, String k) {
        return Math.max(0, (data.getLong(path(p, "cd." + k)) - System.currentTimeMillis() + 999) / 1000);
    }
    private void cooldown(Player p, String k, int seconds) {
        set(p, "cd." + k, System.currentTimeMillis() + seconds * 1000L);
    }
    private int reduced(Player p, int seconds) { return (int) (seconds * (1 - 0.05 * num(p, "mercy"))); }
    private double power(Player p) { return 1 + 0.05 * num(p, "lv"); }

    // ---------- items ----------
    private ItemStack item(String id, Material base, String name) {
        ItemStack it = new ItemStack(base);
        ItemMeta m = it.getItemMeta();
        m.displayName(Component.text(name, NamedTextColor.LIGHT_PURPLE));
        m.setItemModel(new NamespacedKey("tridente", id));
        m.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, id);
        it.setItemMeta(m);
        return it;
    }
    private ItemStack fragment() { return item("soul_fragment", Material.PRISMARINE_CRYSTALS, "Soul Fragment"); }
    private ItemStack core() { return item("awakening_core", Material.HEART_OF_THE_SEA, "Awakening Core"); }
    private String id(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    private void addRecipes() {
        ShapedRecipe f = new ShapedRecipe(new NamespacedKey(this, "soul_fragment"), fragment());
        f.shape("DGD", "GEG", "DGD");
        f.setIngredient('D', Material.DIAMOND);
        f.setIngredient('G', Material.GOLD_BLOCK);
        f.setIngredient('E', Material.ECHO_SHARD);
        Bukkit.addRecipe(f);
        ShapedRecipe c = new ShapedRecipe(new NamespacedKey(this, "awakening_core"), core());
        c.shape("FNF", "NBN", "FNF");
        c.setIngredient('F', new RecipeChoice.ExactChoice(fragment()));
        c.setIngredient('N', Material.NETHERITE_INGOT);
        c.setIngredient('B', Material.DRAGON_BREATH);
        Bukkit.addRecipe(c);
    }

    @EventHandler
    public void craft(PrepareItemCraftEvent e) {
        Recipe r = e.getRecipe();
        if (r == null) return;
        boolean ours = r instanceof Keyed k && k.getKey().getNamespace().equals(new NamespacedKey(this, "x").getNamespace());
        if (!ours) {
            for (ItemStack it : e.getInventory().getMatrix())
                if (id(it) != null) { e.getInventory().setResult(null); return; }
        } else if (isWeapon(id(r.getResult()))) {
            Player p = (Player) e.getView().getPlayer();
            e.getInventory().setResult(WEAPONS.stream().filter(w -> w.soul() == soul(p))
                    .findFirst().map(this::weaponItem).orElse(null));
        } else if (id(r.getResult()) != null && id(r.getResult()).equals("awakening_core")
                && e.getView().getPlayer() instanceof Player p && num(p, "lv") < 5 && num(p, "mercy") < 5) {
            e.getInventory().setResult(null);
        }
    }

    @EventHandler
    public void use(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !e.getAction().isRightClick()) return;
        String id = id(e.getItem());
        if (id == null) return;
        Player p = e.getPlayer();
        if (isWeapon(id) && !p.isSneaking() && e.getClickedBlock() != null
                && e.getClickedBlock().getType().isInteractable()) return; // peti, pintu, dll tetap bisa dibuka
        e.setCancelled(true);
        if (soul(p) == null || downed.containsKey(p.getUniqueId())) return;
        if (isWeapon(id) && !id.equals("kindness_bloom")) { slashSkill(p, id); return; }
        if (id.equals("kindness_bloom") && !downed.containsKey(p.getUniqueId())) { bloom(p, p.getTargetEntity(10) instanceof Player t ? t : p); return; }
        if (id.equals("soul_fragment") && num(p, "cracks") > 0) {
            set(p, "cracks", num(p, "cracks") - 1);
            msg(p, "Retakan diperbaiki. Sisa: " + num(p, "cracks"));
        } else if (id.equals("awakening_core") && !awakened(p) && (num(p, "lv") >= 5 || num(p, "mercy") >= 5)) {
            set(p, "awakened", true);
            msg(p, "Jiwamu BANGKIT!");
            p.playSound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 1, 1);
        } else return;
        e.getItem().setAmount(e.getItem().getAmount() - 1);
        save();
    }

    // ---------- senjata ----------
    private record Weapon(Soul soul, String id, Material base, String name, String info) { }
    private static final List<Weapon> WEAPONS = List.of(
            new Weapon(Soul.DETERMINATION, "determination_sword", Material.NETHERITE_SWORD, "Determination Sword", "+2 damage, +4 saat HP 3 hati ke bawah."),
            new Weapon(Soul.BRAVERY, "bravery_axe", Material.NETHERITE_SWORD, "Bravery Sword", "+20% damage saat HP di bawah separuh."),
            new Weapon(Soul.JUSTICE, "justice_spear", Material.NETHERITE_SWORD, "Justice Sword", "+3 damage ke pemain ber-LV, musuh menyala."),
            new Weapon(Soul.KINDNESS, "kindness_bloom", Material.NETHERITE_SWORD, "Kindness Sword", "Klik kanan: heal diri 2 hati, atau pemain yang dibidik 3 hati."),
            new Weapon(Soul.PATIENCE, "patience_bow", Material.NETHERITE_SWORD, "Patience Sword", "+4 damage setelah sneak 3 detik."),
            new Weapon(Soul.INTEGRITY, "integrity_mace", Material.NETHERITE_SWORD, "Integrity Sword", "+3 damage saat menyerang sambil jatuh."),
            new Weapon(Soul.PERSEVERANCE, "perseverance_crossbow", Material.NETHERITE_SWORD, "Perseverance Sword", "Serangan memperlambat musuh 3 detik."));

    private ItemStack weaponItem(Weapon w) {
        ItemStack it = item(w.id(), w.base(), w.name());
        ItemMeta m = it.getItemMeta();
        m.lore(List.of(Component.text(w.info(), NamedTextColor.GRAY), Component.text("Khusus " + w.soul().title, NamedTextColor.GOLD)));
        it.setItemMeta(m);
        return it;
    }

    // Satu resep untuk semua jiwa; hasilnya diganti sesuai jiwa pembuatnya di craft()
    private void addWeapons() {
        ShapedRecipe r = new ShapedRecipe(new NamespacedKey(this, "soul_sword"), weaponItem(WEAPONS.get(0)));
        r.shape("F", "X", "F");
        r.setIngredient('F', new RecipeChoice.ExactChoice(fragment()));
        r.setIngredient('X', Material.NETHERITE_SWORD);
        Bukkit.addRecipe(r);
    }

    private boolean owns(Player p, String weapon) {
        return active(p) && WEAPONS.stream().anyMatch(w -> w.id().equals(weapon) && w.soul() == soul(p));
    }

    private void weaponHit(EntityDamageByEntityEvent e) {
        if (!(e.getEntity() instanceof LivingEntity target)) return;
        if (!(e.getDamager() instanceof Player p) || e.getCause() != EntityDamageEvent.DamageCause.ENTITY_ATTACK) return;
        String w = id(p.getInventory().getItemInMainHand());
        if (w == null || !owns(p, w)) return;
        double max = p.getAttribute(Attribute.MAX_HEALTH).getValue();
        switch (w) {
            case "determination_sword" -> e.setDamage(e.getDamage() + (p.getHealth() <= 6 ? 4 : 2));
            case "bravery_axe" -> { if (p.getHealth() < max / 2) e.setDamage(e.getDamage() * 1.2); }
            case "justice_spear" -> {
                if (target instanceof Player t && num(t, "lv") > 0) e.setDamage(e.getDamage() + 3);
                target.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 60, 0));
            }
            case "patience_bow" -> {
                Long since = sneakSince.get(p.getUniqueId());
                if (since != null && System.currentTimeMillis() - since >= 3000) e.setDamage(e.getDamage() + 4);
            }
            case "perseverance_crossbow" -> target.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 1));
            case "integrity_mace" -> { if (p.getFallDistance() > 1.5f) e.setDamage(e.getDamage() + 3); }
            default -> { }
        }
    }

    @EventHandler
    public void useOnPlayer(PlayerInteractEntityEvent e) {
        if (e.getHand() != EquipmentSlot.HAND || !(e.getRightClicked() instanceof Player t)) return;
        Player p = e.getPlayer();
        if (!"kindness_bloom".equals(id(p.getInventory().getItemInMainHand()))) return;
        e.setCancelled(true);
        bloom(p, t);
    }

    private void bloom(Player p, Player t) {
        if (!owns(p, "kindness_bloom") || t.isDead() || downed.containsKey(t.getUniqueId()) || downed.containsKey(p.getUniqueId())) return;
        if (left(p, "heal") > 0) return;
        double max = t.getAttribute(Attribute.MAX_HEALTH).getValue();
        t.setHealth(Math.min(max, t.getHealth() + (t == p ? 4 : 6)));
        cooldown(p, "heal", 15);
        arc(p, Soul.KINDNESS.color, 3);
        p.playSound(p, Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.6f, 1.4f);
        burst(t, Soul.KINDNESS);
        t.getWorld().spawnParticle(Particle.HEART, t.getLocation().add(0, 2, 0), 5, 0.4, 0.3, 0.4);
        msg(p, t == p ? "Kamu memulihkan diri." : "Kamu memulihkan " + t.getName() + ".");
    }

    private void belowName(Player p) {
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        var obj = board.getObjective("tridente_soul");
        if (obj == null) {
            obj = board.registerNewObjective("tridente_soul", org.bukkit.scoreboard.Criteria.DUMMY, Component.empty());
            obj.setDisplaySlot(org.bukkit.scoreboard.DisplaySlot.BELOW_NAME);
        }
        Soul so = soul(p);
        Component text = so == null || rolling.contains(p.getUniqueId()) ? Component.text("Tanpa jiwa", NamedTextColor.GRAY)
                : Component.text()
                .append(Component.text(String.valueOf(so.glyph), NamedTextColor.WHITE).font(Key.key("tridente", "hud")))
                .append(Component.text(" " + so.title, net.kyori.adventure.text.format.TextColor.color(so.color.asRGB())))
                .build();
        var score = obj.getScore(p.getName());
        score.setScore(0);
        score.numberFormat(io.papermc.paper.scoreboard.numbers.NumberFormat.fixed(text));
    }

    // ---------- skill senjata ----------
    private final Set<UUID> slashing = new HashSet<>();

    private boolean isWeapon(String id) { return WEAPONS.stream().anyMatch(w -> w.id().equals(id)); }
    private boolean matches(Player p, String id) {
        return WEAPONS.stream().anyMatch(w -> w.id().equals(id) && w.soul() == soul(p));
    }

    @EventHandler
    public void crafter(CrafterCraftEvent e) { // blok Crafter tidak punya jiwa
        if (isWeapon(id(e.getResult()))) e.setCancelled(true);
    }

    private String skillText(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Klik kanan: Creation Split. Tebasan maju 12 blok yang membelah blok dan menembus armor. Jeda 45 detik.";
            case BRAVERY -> "Klik kanan: Brave Arc. Tebasan lebar yang mendorong musuh. Jeda 15 detik.";
            case JUSTICE -> "Klik kanan: Judgment Line. Tebasan jauh, musuh menyala. Jeda 18 detik.";
            case KINDNESS -> "Klik kanan: Bloom. Heal diri, atau pemain yang dibidik. Jeda 15 detik.";
            case PATIENCE -> "Klik kanan: Frozen Cut. Tebasan yang memperlambat. Jeda 18 detik.";
            case INTEGRITY -> "Klik kanan: Sky Slash. Meloncat maju dan menebas sekeliling. Jeda 15 detik.";
            case PERSEVERANCE -> "Klik kanan: Abyss Chain. Tebasan yang menarik musuh. Jeda 18 detik.";
        };
    }

    private void explain(Player p, Soul so) {
        msg(p, "== " + so.title + " ==");
        for (String line : about(so).split("\n")) msg(p, line);
        msg(p, so == Soul.DETERMINATION ? "Skill jiwa: Refuse otomatis, ultimate /soul save" : "Skill jiwa: tahan Shift + tekan F");
        WEAPONS.stream().filter(w -> w.soul() == so).forEach(w -> {
            msg(p, "Senjata: " + w.name() + " (Fragment, Netherite Sword, Fragment)");
            msg(p, skillText(so));
        });
    }

    private void slashSkill(Player p, String id) {
        if (!matches(p, id)) { msg(p, "Senjata ini bukan milik jiwamu."); return; }
        if (!owns(p, id)) { msg(p, "Jiwamu retak."); return; }
        if (left(p, "blade") > 0) { msg(p, "Skill senjata siap dalam " + left(p, "blade") + " detik"); return; }
        Soul so = soul(p);
        double range = 5, damage = 5, width = 0.5; // width = seberapa sempit tebasan
        int cd = 18;
        switch (so) {
            case DETERMINATION -> { range = 12; damage = 6; width = 0.9; cd = 45; }
            case BRAVERY -> { range = 4; damage = 6; width = 0.2; cd = 15; }
            case JUSTICE -> { range = 12; width = 0.95; }
            case PATIENCE -> { range = 6; damage = 4; }
            case INTEGRITY -> {
                range = 4; width = -1; cd = 15;
                p.setVelocity(p.getLocation().getDirection().multiply(0.8).setY(0.5));
            }
            case PERSEVERANCE -> damage = 4;
            default -> { }
        }
        cooldown(p, "blade", reduced(p, cd));
        vfx(p, so);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_SWEEP, 0.6f, 1.0f);
        p.getWorld().playSound(p.getLocation(), Sound.BLOCK_AMETHYST_BLOCK_CHIME, 0.4f, so == Soul.BRAVERY ? 0.7f : 1.3f);
        Vector look = p.getEyeLocation().getDirection();
        slashing.add(p.getUniqueId());
        try {
            for (Entity en : p.getNearbyEntities(range, range, range)) {
                if (!(en instanceof LivingEntity le) || !p.hasLineOfSight(le)) continue;
                if (en instanceof Player o && (friend(p, o) || downed.containsKey(o.getUniqueId()))) continue;
                Vector to = le.getLocation().add(0, 1, 0).toVector().subtract(p.getEyeLocation().toVector());
                if (to.length() > range || to.lengthSquared() == 0 || to.clone().normalize().dot(look) < width) continue;
                if (so == Soul.DETERMINATION)
                    le.damage(damage * power(p), org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.MAGIC)
                            .withCausingEntity(p).withDirectEntity(p).build());
                else le.damage(damage * power(p), p);
                if (so == Soul.BRAVERY) le.setVelocity(look.clone().setY(0).multiply(1).setY(0.4));
                if (so == Soul.JUSTICE) le.addPotionEffect(new PotionEffect(PotionEffectType.GLOWING, 100, 0));
                if (so == Soul.PATIENCE) le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 60, 3));
                if (so == Soul.PERSEVERANCE) le.setVelocity(to.clone().normalize().multiply(-0.9).setY(0.3));
            }
        } finally {
            slashing.remove(p.getUniqueId());
        }
        if (so == Soul.DETERMINATION && getConfig().getBoolean("hancurkan-blok")) split(p);
    }

    private void split(Player p) { // celah selebar 3 dan setinggi 3 blok, maju 1 blok per tick
        Location start = p.getEyeLocation();
        Vector dir = start.getDirection();
        Vector right = p.getLocation().getDirection().setY(0).normalize().crossProduct(new Vector(0, 1, 0));
        double feet = p.getLocation().getY();
        for (int i = 2; i <= 12; i++) {
            final int step = i;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!p.isOnline()) return;
                Location center = start.clone().add(dir.clone().multiply(step));
                for (int side = -1; side <= 1; side++)
                    for (int up = -1; up <= 1; up++) {
                        Block b = center.clone().add(right.clone().multiply(side)).add(0, up, 0).getBlock();
                        if (b.getY() < feet - 0.5 && dir.getY() > -0.35) continue; // lantai aman kalau tidak membidik ke bawah
                        if (b.getType().isAir() || b.isLiquid() || b.getType().getHardness() < 0) continue;
                        BlockBreakEvent ev = new BlockBreakEvent(b, p);
                        if (ev.callEvent()) b.breakNaturally(true);
                    }
            }, step);
        }
    }

    // ---------- VFX ----------
    private final Map<UUID, Long> lastSwing = new HashMap<>();

    private void slash(Player p, Soul so, double ahead, double side, float roll, float size, double speed, int life) {
        Location at = p.getEyeLocation().subtract(0, 0.35, 0);
        Vector dir = at.getDirection();
        Vector right = p.getLocation().getDirection().setY(0).normalize().crossProduct(new Vector(0, 1, 0));
        at.add(dir.clone().multiply(ahead)).add(right.multiply(side));
        ItemStack img = new ItemStack(Material.PAPER);
        ItemMeta m = img.getItemMeta();
        m.setItemModel(new NamespacedKey("tridente", "slash_" + so.name().toLowerCase(Locale.ROOT)));
        img.setItemMeta(m);
        ItemDisplay d = at.getWorld().spawn(at, ItemDisplay.class, x -> {
            x.setItemStack(img);
            x.setPersistent(false);
            x.setBrightness(new Display.Brightness(15, 15));
            x.setTeleportDuration(1);
            x.setTransformation(new org.bukkit.util.Transformation(new org.joml.Vector3f(),
                    new org.joml.Quaternionf().rotateZ((float) Math.toRadians(roll)).rotateX((float) -Math.PI / 2),
                    new org.joml.Vector3f(size, size, size), new org.joml.Quaternionf()));
        });
        Vector move = dir.clone().multiply(speed);
        for (int i = 1; i < life; i++)
            Bukkit.getScheduler().runTaskLater(this, () -> { if (d.isValid()) d.teleport(d.getLocation().add(move)); }, i);
        Bukkit.getScheduler().runTaskLater(this, d::remove, life);
    }

    private void later(long ticks, Runnable r) { Bukkit.getScheduler().runTaskLater(this, r, ticks); }

    private void vfx(Player p, Soul so) {
        switch (so) {
            case DETERMINATION -> { // satu tebasan tegak raksasa yang melaju
                slash(p, so, 1.5, 0, 90, 4f, 1.0, 12);
                p.getWorld().playSound(p.getLocation(), Sound.ENTITY_WARDEN_SONIC_BOOM, 0.25f, 1.6f);
            }
            case BRAVERY -> { // tiga tebasan beruntun
                slash(p, so, 1.8, 0, 25, 3f, 0.3, 5);
                later(3, () -> slash(p, so, 2.0, 0, -25, 3f, 0.3, 5));
                later(6, () -> slash(p, so, 2.2, 0, 0, 4.5f, 0.4, 6));
            }
            case JUSTICE -> { // tombak cahaya: tebasan kecil melesat
                for (int i = 0; i < 4; i++) later(i * 2L, () -> slash(p, so, 1.5, 0, 90, 1.8f, 1.3, 9));
            }
            case KINDNESS -> { }
            case PATIENCE -> { // bentuk X beku
                slash(p, so, 2.2, 0, 45, 3.5f, 0.15, 14);
                slash(p, so, 2.2, 0, -45, 3.5f, 0.15, 14);
                p.getWorld().spawnParticle(Particle.SNOWFLAKE, p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(3)), 50, 1, 1, 1, 0.02);
            }
            case INTEGRITY -> { // pusaran keliling badan
                Location origin = p.getLocation();
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4;
                    later(i, () -> {
                        Location spot = p.getLocation().add(Math.cos(a) * 2, 1, Math.sin(a) * 2);
                        p.getWorld().spawnParticle(Particle.DUST, spot, 15, 0.4, 0.2, 0.4, 0, new Particle.DustOptions(so.color, 1.5f));
                        p.getWorld().spawnParticle(Particle.SWEEP_ATTACK, spot, 1);
                    });
                }
                slash(p, so, 1.5, 0, 0, 5f, 0.2, 8);
            }
            case PERSEVERANCE -> { // tebasan kembali menarik ke arah pemakai
                slash(p, so, 5, -1.2, 60, 3f, -0.45, 9);
                slash(p, so, 5, 1.2, -60, 3f, -0.45, 9);
            }
        }
    }

    @EventHandler
    public void swingVfx(io.papermc.paper.event.player.PlayerArmSwingEvent e) { // efek klik kiri
        Player p = e.getPlayer();
        String w = id(p.getInventory().getItemInMainHand());
        if (e.getHand() != EquipmentSlot.HAND || w == null || !isWeapon(w) || !owns(p, w)) return;
        if (downed.containsKey(p.getUniqueId()) || p.getTargetBlockExact(4) != null) return; // diam saat menambang
        long now = System.currentTimeMillis(), last = lastSwing.getOrDefault(p.getUniqueId(), 0L);
        if (now - last < 450) return;
        lastSwing.put(p.getUniqueId(), now);
        slash(p, soul(p), 1.6, 0, ThreadLocalRandom.current().nextBoolean() ? 30 : -30, 1.8f, 0.2, 4);
        p.getWorld().playSound(p.getLocation(), Sound.ENTITY_PLAYER_ATTACK_WEAK, 0.3f, 1.4f);
    }

    private void arc(Player p, Color color, double range) {
        Location base = p.getEyeLocation().subtract(0, 0.4, 0);
        Vector forward = base.getDirection();
        Vector right = p.getLocation().getDirection().setY(0).normalize().crossProduct(new Vector(0, 1, 0));
        double reach = Math.min(range, 4);
        var dust = new Particle.DustOptions(color, 1.2f);
        for (double a = -70; a <= 70; a += 7) {
            double r = Math.toRadians(a);
            Vector v = forward.clone().multiply(Math.cos(r) * reach).add(right.clone().multiply(Math.sin(r) * reach));
            p.getWorld().spawnParticle(Particle.DUST, base.clone().add(v), 3, 0.08, 0.08, 0.08, 0, dust);
        }
        for (double d = reach; d <= range; d += 0.5)
            p.getWorld().spawnParticle(Particle.DUST, base.clone().add(forward.clone().multiply(d)), 3, 0.1, 0.1, 0.1, 0, dust);
        p.getWorld().spawnParticle(Particle.SWEEP_ATTACK, base.clone().add(forward.clone().multiply(2)), 1);
    }

    // ---------- HP bar & panduan ----------
    private void hud() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            belowName(p);
            Soul so = soul(p);
            if (so == null || rolling.contains(p.getUniqueId()) || downed.containsKey(p.getUniqueId())) continue;
            int hearts = (int) Math.ceil(p.getAttribute(Attribute.MAX_HEALTH).getValue() / 2);
            int hp = (int) Math.ceil(p.getHealth());
            StringBuilder bar = new StringBuilder();
            for (int i = 0; i < hearts; i++)
                bar.append(hp >= i * 2 + 2 ? so.glyph : hp == i * 2 + 1 ? (char) (so.glyph + 0x20) : '\uE010');
            String state = num(p, "cracks") >= 3 ? "RETAK" : so == Soul.DETERMINATION ? (left(p, "refuse") > 0 ? "Refuse " + left(p, "refuse") + "s" : "Refuse siap")
                    : left(p, "skill") > 0 ? "Skill " + left(p, "skill") + "s" : "Skill siap";
            p.sendActionBar(Component.text()
                    .append(Component.text(bar.toString(), NamedTextColor.WHITE).font(Key.key("tridente", "hud")))
                    .append(Component.text("  " + state, net.kyori.adventure.text.format.TextColor.color(so.color.asRGB()))));
        }
    }

    private String about(Soul so) {
        return switch (so) {
            case DETERMINATION -> "Pasif: Regen saat HP rendah.\nRefuse: selamat dari pukulan mematikan.\n/soul save: kembali ke posisi dan HP semula.";
            case BRAVERY -> "Pasif: Strength saat HP rendah.\nCharge: dash menerjang musuh.\nCocok untuk petarung dekat.";
            case JUSTICE -> "Pasif: +15% damage pedang ke musuh yang menyala.\nJudgment: musuh menyala.\nCocok untuk pemburu target.";
            case KINDNESS -> "Pasif: lapar lebih lambat.\nBarrier: perisai dan heal untukmu dan teman.\nCocok untuk support.";
            case PATIENCE -> "Pasif: damage naik setelah sneak.\nStill: musuh melambat.\nCocok untuk penyergap.";
            case INTEGRITY -> "Pasif: tanpa fall damage.\nLeap: lompat tinggi.\nCocok untuk mobilitas.";
            case PERSEVERANCE -> "Pasif: tahan knockback.\nWeb: jaring musuh.\nCocok untuk menahan lawan.";
        };
    }

    private void guide(Player p) {
        List<Component> pages = new ArrayList<>();
        pages.add(Component.text("TRIDENTE SOUL\n\n/soul roll: dapat jiwa\nShift+F: skill\n/soul friend <nama>: teman\n/soul info: status"));
        pages.add(Component.text("LV: naik saat membunuh, turun saat mati. Damage skill naik, max HP berkurang.\n\nMercy: naik tiap 3 jam damai. Cooldown berkurang."));
        pages.add(Component.text("Retakan: +1 tiap mati. Retakan 3 mengunci jiwa.\n\nFragment: DGD / GEG / DGD\nD diamond, G blok emas, E echo shard."));
        pages.add(Component.text("Core (LV/Mercy 5): FNF / NBN / FNF\nF fragment, N netherite ingot, B dragon breath.\n\nSenjata: susun tegak Fragment, netherite sword, Fragment."));
        pages.add(Component.text("Knock\n\nJongkok + klik kiri: eksekusi\nJongkok + klik kanan: ampuni"));
        for (Weapon w : WEAPONS) {
            pages.add(Component.text(w.soul().title + "\n\n" + about(w.soul())));
            pages.add(Component.text(w.name() + "\n\n" + skillText(w.soul())));
            pages.add(Component.text(w.name() + "\n\nBonus: " + w.info() + "\n\nCraft: Fragment, Netherite Sword, Fragment (tegak). Hanya jiwa " + w.soul().title + "."));
        }
        p.openBook(net.kyori.adventure.inventory.Book.book(Component.text("Panduan"), Component.text("Tridente"), pages));
    }

    // ---------- commands ----------
    @Override
    public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        String sub = a.length == 0 ? "" : a[0].toLowerCase(Locale.ROOT);
        if (sub.equals("set")) {
            if (!s.isOp() || a.length < 3) { s.sendMessage("Khusus admin: /soul set <pemain> <jiwa>"); return true; }
            Player t = Bukkit.getPlayerExact(a[1]);
            Soul found = Arrays.stream(Soul.values()).filter(x -> x.name().equalsIgnoreCase(a[2])).findFirst().orElse(null);
            if (t == null || found == null) { s.sendMessage("Pemain atau jiwa tidak ditemukan."); return true; }
            set(t, "soul", found.name()); set(t, "awakened", false); refresh(t); save();
            s.sendMessage("Selesai.");
            return true;
        }
        if (!(s instanceof Player p)) return true;
        switch (sub) {
            case "roll" -> roll(p);
            case "info" -> {
                Soul so = soul(p);
                if (so == null) msg(p, "Belum punya jiwa. Ketik /soul roll");
                else msg(p, so.title + " | LV " + num(p, "lv") + " | Mercy " + num(p, "mercy")
                        + " | Retakan " + num(p, "cracks") + "/3 | Awakening " + (awakened(p) ? "ya" : "belum"));
                if (so != null) explain(p, so);
            }
            case "list" -> { for (Soul so : Soul.values()) msg(p, so.title + " " + so.weight + "%"); }
            case "save" -> rewind(p);
            case "guide" -> guide(p);
            case "friend" -> {
                Player t = a.length > 1 ? Bukkit.getPlayerExact(a[1]) : null;
                if (t == null || t == p) { msg(p, "/soul friend <pemain online>"); return true; }
                List<String> list = data.getStringList(path(p, "friends"));
                String u = t.getUniqueId().toString();
                boolean removed = list.remove(u);
                if (!removed) list.add(u);
                set(p, "friends", list); save();
                msg(p, t.getName() + (removed ? " dihapus dari teman." : " ditambahkan sebagai teman."));
            }
            default -> msg(p, "/soul roll, guide, info, list, save, friend <nama>");
        }
        return true;
    }

    private void msg(Player p, String t) { p.sendMessage(Component.text("[Soul] " + t, NamedTextColor.LIGHT_PURPLE)); }

    private void show(Player p, Soul so, String sub) {
        p.showTitle(Title.title(
                Component.text(String.valueOf(so.glyph), NamedTextColor.WHITE).font(Key.key("tridente", "souls")),
                Component.text(sub)));
    }

    private void roll(Player p) {
        if (soul(p) != null || rolling.contains(p.getUniqueId())) { msg(p, "Kamu sudah punya jiwa."); return; }
        int n = ThreadLocalRandom.current().nextInt(100);
        Soul result = null;
        for (Soul so : Soul.values()) { n -= so.weight; if (n < 0) { result = so; break; } }
        final Soul got = result;
        set(p, "soul", got.name()); save(); // disimpan dulu supaya relog tidak bisa roll ulang
        rolling.add(p.getUniqueId());
        for (int i = 0; i < 20; i++) {
            Soul frame = Soul.values()[i % 7];
            Bukkit.getScheduler().runTaskLater(this, () -> {
                show(p, frame, frame.title);
                p.playSound(p, Sound.UI_BUTTON_CLICK, 0.5f, 1.5f);
            }, i * 4L);
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            rolling.remove(p.getUniqueId());
            if (!p.isOnline()) return;
            show(p, got, "Jiwamu: " + got.title);
            p.playSound(p, Sound.ENTITY_PLAYER_LEVELUP, 1, 1);
            refresh(p);
            explain(p, got);
            if (got == Soul.DETERMINATION)
                Bukkit.broadcast(Component.text(p.getName() + " mendapatkan DETERMINATION!", NamedTextColor.RED));
        }, 85);
    }

    private void rewind(Player p) {
        if (soul(p) != Soul.DETERMINATION || !active(p)) { msg(p, "Hanya untuk Determination yang aktif."); return; }
        if (left(p, "save") > 0) { msg(p, "SAVE siap dalam " + left(p, "save") / 60 + " menit."); return; }
        cooldown(p, "save", 86400); save();
        Location at = p.getLocation(); double hp = p.getHealth();
        msg(p, "SAVE! Kembali dalam 10 detik.");
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline() || p.isDead() || downed.containsKey(p.getUniqueId())) return;
            p.teleport(at);
            p.setHealth(Math.min(hp, p.getAttribute(Attribute.MAX_HEALTH).getValue()));
            burst(p, Soul.DETERMINATION);
        }, 200);
    }

    // ---------- skill (Shift + F) ----------
    @EventHandler(ignoreCancelled = true)
    public void cast(PlayerSwapHandItemsEvent e) {
        Player p = e.getPlayer();
        if (!p.isSneaking() || soul(p) == null || downed.containsKey(p.getUniqueId())) return;
        e.setCancelled(true);
        if (!active(p)) { msg(p, "Jiwamu retak. Perbaiki dengan Soul Fragment."); return; }
        Soul so = soul(p);
        if (so == Soul.DETERMINATION) { msg(p, "Refuse aktif otomatis. Ultimate: /soul save"); return; }
        if (left(p, "skill") > 0) { msg(p, "Cooldown " + left(p, "skill") + " detik"); return; }
        boolean aw = awakened(p);
        Player target = p.getTargetEntity(30) instanceof Player t && !friend(p, t) ? t : null;
        if ((so == Soul.JUSTICE || so == Soul.PERSEVERANCE || (so == Soul.PATIENCE && !aw)) && target == null) {
            msg(p, "Bidik seorang musuh dulu"); return;
        }
        switch (so) {
            case BRAVERY -> {
                dash(p);
                if (aw) Bukkit.getScheduler().runTaskLater(this, () -> dash(p), 15);
            }
            case JUSTICE -> {
                effect(target, PotionEffectType.GLOWING, 10, 0);
                if (aw) effect(target, PotionEffectType.WEAKNESS, 10, 0);
            }
            case KINDNESS -> {
                double r = aw ? 12 : 6;
                List<Player> group = new ArrayList<>(p.getWorld().getNearbyPlayers(p.getLocation(), r));
                group.removeIf(o -> o != p && !friend(p, o));
                for (Player o : group) {
                    effect(o, PotionEffectType.ABSORPTION, 15, 1);
                    effect(o, PotionEffectType.REGENERATION, 5, 1);
                    burst(o, so);
                }
            }
            case PATIENCE -> {
                if (aw) {
                    for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8))
                        if (o != p && !friend(p, o)) effect(o, PotionEffectType.SLOWNESS, 3, 4);
                } else effect(target, PotionEffectType.SLOWNESS, 3, 4);
            }
            case INTEGRITY -> {
                p.setVelocity(p.getLocation().getDirection().multiply(0.6).setY(1.2));
                if (aw) Bukkit.getScheduler().runTaskLater(this, () -> shockwave(p, 0), 10);
            }
            case PERSEVERANCE -> web(target, aw ? 1 : 0);
            default -> { }
        }
        cooldown(p, "skill", reduced(p, so.cooldown));
        burst(p, so);
        p.playSound(p, Sound.ENTITY_EVOKER_CAST_SPELL, 1, 1.2f);
    }

    private void dash(Player p) {
        if (!p.isOnline() || p.isDead()) return;
        Vector v = p.getLocation().getDirection().multiply(1.6);
        v.setY(Math.min(v.getY(), 0.4) + 0.2);
        p.setVelocity(v);
        Set<UUID> hit = new HashSet<>();
        for (int i = 0; i < 8; i++)
            Bukkit.getScheduler().runTaskLater(this, () -> {
                for (Entity en : p.getNearbyEntities(1.5, 1.5, 1.5))
                    if (en instanceof LivingEntity le && !(en instanceof Player o && friend(p, o)) && hit.add(en.getUniqueId()))
                        le.damage(4 * power(p), p);
            }, i);
    }

    private void shockwave(Player p, int ticks) {
        if (!p.isOnline() || p.isDead() || ticks > 200) return;
        if (!p.isOnGround()) { Bukkit.getScheduler().runTaskLater(this, () -> shockwave(p, ticks + 2), 2); return; }
        for (Entity en : p.getNearbyEntities(4, 2, 4))
            if (en instanceof LivingEntity le && !(en instanceof Player o && friend(p, o))) {
                le.damage(4 * power(p), p);
                le.setVelocity(new Vector(0, 0.6, 0));
            }
        burst(p, Soul.INTEGRITY);
    }

    private void web(Player t, int radius) {
        List<Block> placed = new ArrayList<>();
        for (int x = -radius; x <= radius; x++)
            for (int z = -radius; z <= radius; z++) {
                Block b = t.getLocation().getBlock().getRelative(x, 0, z);
                if (b.getType() == Material.AIR) { b.setType(Material.COBWEB, false); webs.add(b); placed.add(b); }
            }
        Bukkit.getScheduler().runTaskLater(this, () -> placed.forEach(b -> {
            if (webs.remove(b) && b.getType() == Material.COBWEB) b.setType(Material.AIR, false);
        }), 100);
    }

    @EventHandler
    public void breakWeb(BlockBreakEvent e) { if (webs.contains(e.getBlock())) e.setDropItems(false); }

    @EventHandler
    public void flow(BlockFromToEvent e) { if (webs.contains(e.getToBlock())) e.setCancelled(true); }

    private void effect(Player p, PotionEffectType type, int seconds, int amp) {
        p.addPotionEffect(new PotionEffect(type, seconds * 20, amp));
    }

    private void burst(Player p, Soul so) {
        p.getWorld().spawnParticle(Particle.DUST, p.getLocation().add(0, 2.2, 0), 30, 0.4, 0.3, 0.4, 0,
                new Particle.DustOptions(so.color, 1.3f));
    }

    // ---------- pasif ----------
    private void passives() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!active(p)) continue;
            Soul so = soul(p);
            if (so == Soul.DETERMINATION && p.getHealth() <= 6) effect(p, PotionEffectType.REGENERATION, 3, 0);
            if (so == Soul.BRAVERY && p.getHealth() <= 8) effect(p, PotionEffectType.STRENGTH, 3, 0);
            for (Player o : p.getWorld().getNearbyPlayers(p.getLocation(), 8)) {
                if (o == p || !active(o) || !friend(p, o)) continue;
                Soul other = soul(o);
                if (pair(so, other, Soul.BRAVERY, Soul.KINDNESS)) effect(p, PotionEffectType.REGENERATION, 3, 0);
                if (pair(so, other, Soul.JUSTICE, Soul.PATIENCE)) effect(p, PotionEffectType.SPEED, 3, 0);
                if (pair(so, other, Soul.INTEGRITY, Soul.PERSEVERANCE)) effect(p, PotionEffectType.RESISTANCE, 3, 0);
            }
        }
    }

    private boolean pair(Soul a, Soul b, Soul x, Soul y) { return (a == x && b == y) || (a == y && b == x); }

    private void refresh(Player p) {
        int lv = num(p, "lv");
        p.getAttribute(Attribute.MAX_HEALTH).setBaseValue(20 - (lv >= 2 ? 2 : 0) - (lv >= 4 ? 2 : 0));
        p.getAttribute(Attribute.KNOCKBACK_RESISTANCE).setBaseValue(active(p) && soul(p) == Soul.PERSEVERANCE ? 0.4 : 0);
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team red = board.getTeam("tridente_red");
        if (red == null) { red = board.registerNewTeam("tridente_red"); red.color(NamedTextColor.RED); }
        if (lv >= 4) red.addEntry(p.getName()); else red.removeEntry(p.getName());
    }

    @EventHandler public void join(PlayerJoinEvent e) {
        refresh(e.getPlayer());
        if (soul(e.getPlayer()) == null) msg(e.getPlayer(), "Ketik /soul roll untuk mendapatkan jiwamu!");
    }

    @EventHandler public void sneak(PlayerToggleSneakEvent e) {
        if (e.isSneaking()) sneakSince.put(e.getPlayer().getUniqueId(), System.currentTimeMillis());
        else sneakSince.remove(e.getPlayer().getUniqueId());
    }

    @EventHandler(ignoreCancelled = true)
    public void hunger(FoodLevelChangeEvent e) {
        if (e.getEntity() instanceof Player p && active(p) && soul(p) == Soul.KINDNESS
                && e.getFoodLevel() < p.getFoodLevel() && ThreadLocalRandom.current().nextBoolean())
            e.setCancelled(true);
    }

    @EventHandler(ignoreCancelled = true)
    public void bonus(EntityDamageByEntityEvent e) {
        if (e.getDamager() instanceof Player d && slashing.contains(d.getUniqueId())) return;
        if (e.getDamager() instanceof Player j && active(j) && soul(j) == Soul.JUSTICE
                && e.getCause() == EntityDamageEvent.DamageCause.ENTITY_ATTACK
                && e.getEntity() instanceof LivingEntity t && t.hasPotionEffect(PotionEffectType.GLOWING))
            e.setDamage(e.getDamage() * 1.15); // dihitung sebelum pedang memberi glowing
        weaponHit(e);
        if (e.getDamager() instanceof Player p && active(p) && soul(p) == Soul.PATIENCE) {
            Long since = sneakSince.get(p.getUniqueId());
            if (since != null && System.currentTimeMillis() - since >= 3000) e.setDamage(e.getDamage() * 1.15);
        }
    }

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
    public void damage(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || !active(p)) return;
        if (downed.containsKey(p.getUniqueId()) || finishing.contains(p.getUniqueId())) return;
        Soul so = soul(p);
        if (so == Soul.INTEGRITY && e.getCause() == EntityDamageEvent.DamageCause.FALL) { e.setCancelled(true); return; }
        if (so != Soul.DETERMINATION || e.getFinalDamage() < p.getHealth() || left(p, "refuse") > 0) return;
        if (e.getCause() == EntityDamageEvent.DamageCause.VOID || e.getCause() == EntityDamageEvent.DamageCause.KILL) return;
        if (p.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                || p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) return;
        e.setCancelled(true);
        p.setHealth(4);
        cooldown(p, "refuse", reduced(p, so.cooldown));
        if (awakened(p)) effect(p, PotionEffectType.RESISTANCE, 5, 0);
        burst(p, so);
        msg(p, "Tapi jiwamu menolak menyerah!");
    }

    // ---------- knockout ----------
    private static final class Down {
        long until; UUID attacker; Block fake;
    }
    private final Map<UUID, Down> downed = new HashMap<>();
    private final Set<UUID> finishing = new HashSet<>();

    @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGHEST)
    public void knock(EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p) || finishing.contains(p.getUniqueId())) return;
        var cause = e.getCause();
        if (cause == EntityDamageEvent.DamageCause.VOID || cause == EntityDamageEvent.DamageCause.KILL) return;
        if (downed.containsKey(p.getUniqueId())) { e.setCancelled(true); return; }
        if (e.getFinalDamage() < p.getHealth()) return;
        if (p.getInventory().getItemInMainHand().getType() == Material.TOTEM_OF_UNDYING
                || p.getInventory().getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING) return;
        e.setCancelled(true);
        Down d = new Down();
        d.until = System.currentTimeMillis() + 60_000;
        if (e instanceof EntityDamageByEntityEvent by) {
            if (by.getDamager() instanceof Player a) d.attacker = a.getUniqueId();
            else if (by.getDamager() instanceof Projectile pr && pr.getShooter() instanceof Player a) d.attacker = a.getUniqueId();
        }
        downed.put(p.getUniqueId(), d);
        p.setHealth(2);
        p.setFireTicks(0);
        p.leaveVehicle();
        p.closeInventory();
        p.setPose(Pose.SWIMMING, true);
        p.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 1200, 3));
        msg(p, "Kamu knock! Tunggu diampuni, atau kamu mati dalam 60 detik.");
    }

    private void standUp(Player p) {
        Down d = downed.remove(p.getUniqueId());
        if (d == null) return;
        if (d.fake != null) p.sendBlockChange(d.fake.getLocation(), d.fake.getBlockData());
        p.setPose(Pose.STANDING, false);
        p.removePotionEffect(PotionEffectType.SLOWNESS);
    }

    private void finish(Player victim, Player killer) {
        standUp(victim);
        finishing.add(victim.getUniqueId());
        if (killer != null)
            victim.damage(100000, org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.PLAYER_ATTACK)
                    .withCausingEntity(killer).withDirectEntity(killer).build());
        if (!victim.isDead()) victim.setHealth(0);
        finishing.remove(victim.getUniqueId());
    }

    private void downTick() {
        for (UUID u : new ArrayList<>(downed.keySet())) {
            Player p = Bukkit.getPlayer(u);
            Down d = downed.get(u);
            if (p == null || d == null) continue;
            if (System.currentTimeMillis() >= d.until) {
                finish(p, d.attacker == null ? null : Bukkit.getPlayer(d.attacker));
                continue;
            }
            // blok palsu di atas badan supaya layar pemain sendiri juga merangkak
            Block above = p.getLocation().getBlock().getRelative(0, 1, 0);
            if (d.fake != null && !d.fake.equals(above)) p.sendBlockChange(d.fake.getLocation(), d.fake.getBlockData());
            if (above.getType().isAir()) {
                p.sendBlockChange(above.getLocation(), Material.BARRIER.createBlockData());
                d.fake = above;
            } else d.fake = null;
            p.sendActionBar(Component.text("KNOCK " + (d.until - System.currentTimeMillis()) / 1000 + "s", NamedTextColor.RED));
        }
    }

    @EventHandler
    public void execute(io.papermc.paper.event.player.PrePlayerAttackEntityEvent e) {
        Player p = e.getPlayer();
        if (downed.containsKey(p.getUniqueId())) { e.setCancelled(true); return; }
        if (!(e.getAttacked() instanceof Player t) || !downed.containsKey(t.getUniqueId())) return;
        e.setCancelled(true);
        if (p.isSneaking()) finish(t, p);
    }

    @EventHandler
    public void spare(PlayerInteractEntityEvent e) {
        Player p = e.getPlayer();
        if (e.getHand() != EquipmentSlot.HAND || !p.isSneaking() || downed.containsKey(p.getUniqueId())) return;
        if (!(e.getRightClicked() instanceof Player t) || !downed.containsKey(t.getUniqueId())) return;
        e.setCancelled(true);
        standUp(t);
        t.setHealth(Math.min(6, t.getAttribute(Attribute.MAX_HEALTH).getValue()));
        msg(t, p.getName() + " mengampunimu.");
        String key = "spare:" + p.getUniqueId() + ":" + t.getUniqueId();
        long now = System.currentTimeMillis();
        if (soul(p) != null && now - killTimes.getOrDefault(key, 0L) > 3_600_000) {
            killTimes.put(key, now);
            set(p, "mercy", Math.min(5, num(p, "mercy") + 1));
            msg(p, "Mercy +1");
            save();
        }
    }

    @EventHandler public void downInteract(PlayerInteractEvent e) {
        if (downed.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downDrop(PlayerDropItemEvent e) {
        if (downed.containsKey(e.getPlayer().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downHeal(EntityRegainHealthEvent e) {
        if (downed.containsKey(e.getEntity().getUniqueId())) e.setCancelled(true);
    }

    @EventHandler public void downQuit(PlayerQuitEvent e) {
        Down d = downed.get(e.getPlayer().getUniqueId());
        if (d != null) finish(e.getPlayer(), d.attacker == null ? null : Bukkit.getPlayer(d.attacker));
    }

    // ---------- LV, Mercy, retakan ----------
    @EventHandler
    public void death(PlayerDeathEvent e) {
        Player v = e.getPlayer();
        standUp(v);
        Player k = v.getKiller();
        if (soul(v) != null) {
            set(v, "cracks", Math.min(3, num(v, "cracks") + 1));
            set(v, "lv", Math.max(0, num(v, "lv") - 1));
        }
        if (k != null && k != v && soul(k) != null) {
            String key = k.getUniqueId() + ":" + v.getUniqueId();
            long now = System.currentTimeMillis();
            if (now - killTimes.getOrDefault(key, 0L) > 3_600_000) {
                killTimes.put(key, now);
                set(k, "lv", Math.min(5, num(k, "lv") + 1));
            }
            set(k, "mercy", Math.max(0, num(k, "mercy") - 1));
            set(k, "minutes", 0);
            refresh(k);
        }
        save();
    }

    @EventHandler public void respawn(PlayerRespawnEvent e) {
        Bukkit.getScheduler().runTask(this, () -> refresh(e.getPlayer()));
    }

    private void mercyTick() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            Location now = p.getLocation(), before = lastSeen.put(p.getUniqueId(), now);
            if (soul(p) == null || before == null || before.equals(now)) continue; // AFK
            int m = num(p, "minutes") + 1;
            if (m >= 180) {
                m = 0;
                set(p, "mercy", Math.min(5, num(p, "mercy") + 1));
                msg(p, "Mercy sekarang " + num(p, "mercy"));
            }
            set(p, "minutes", m);
        }
    }
}
