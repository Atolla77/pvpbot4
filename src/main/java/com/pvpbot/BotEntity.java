package com.pvpbot;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.ThrownEnderpearl;
import net.minecraft.world.entity.projectile.ThrownPotion;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.Potion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

public class BotEntity extends PathfinderMob {
    /** Same walking speed as a player (0.1). Sprinting adds the usual +30 %. */
    public static final double BASE_SPEED = 0.1D;

    public enum Weapon { SWORD, AXE, MACE }

    /** Mercenary orders. IDLE = no order (the old behaviour). */
    public enum Order { IDLE, FOLLOW, WANDER, STOP }

    private static final EntityDataAccessor<String> DATA_SKIN =
            SynchedEntityData.defineId(BotEntity.class, EntityDataSerializers.STRING);

    private static final EquipmentSlot[] SLOTS = {
            EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND,
            EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
    };

    private record Web(BlockPos pos, long expiresAt) {
    }

    private final BotMoveControl botMove;

    private BotMode mode = BotMode.OWNER;
    private BotDifficulty difficulty = BotDifficulty.NORMAL;
    private BotKit kit = BotKit.IRON;
    private UUID ownerId = null;
    private String team = "";
    private String nick = "";

    // Mercenary orders
    private Order order = Order.IDLE;
    private UUID commanderId = null;
    private Vec3 anchor = null;
    private Vec3 slot = null;
    private float slotYaw = 0.0F;
    private int formIndex = 0;
    private int formCount = 1;

    // Gear and supplies (the "hotbar" of the bot)
    private ItemStack swordStack = ItemStack.EMPTY;
    private ItemStack axeStack = ItemStack.EMPTY;
    private ItemStack maceStack = ItemStack.EMPTY;
    private Weapon weapon = Weapon.SWORD;
    private boolean shieldKit = false;
    private int gapples = 0;
    private int healPotions = 0;
    private int pearls = 0;
    private int pendingBuffs = 0;
    private int totems = 0;
    private int webs = 0;
    private int windCharges = 0;
    private int waterBuckets = 0;

    // Water bucket escape from cobwebs
    private int stuckTicks = 0;
    private int waterCooldown = 0;
    private int waterTicks = 0;
    private BlockPos waterPos = null;

    private boolean totemEquipped = false;
    private boolean teamRestored = false;
    private int lastSwitchTick = 0;
    private final List<Web> placedWebs = new ArrayList<>();

    // Eating / drinking state
    private int busyTicks = 0;
    private PotionContents pendingEffects = null;

    public BotEntity(EntityType<? extends BotEntity> type, Level level) {
        super(type, level);
        this.botMove = new BotMoveControl(this);
        this.moveControl = this.botMove;
        this.setPersistenceRequired();
    }

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0D)
                .add(Attributes.MOVEMENT_SPEED, BASE_SPEED)
                .add(Attributes.ATTACK_DAMAGE, 1.0D)
                .add(Attributes.ATTACK_SPEED, 4.0D)
                .add(Attributes.ATTACK_KNOCKBACK, 0.0D)
                .add(Attributes.FOLLOW_RANGE, 40.0D);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(DATA_SKIN, "steve");
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new PvpBotCombatGoal(this));
        this.goalSelector.addGoal(2, new BotOrderGoal(this));
        this.goalSelector.addGoal(6, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(7, new RandomLookAroundGoal(this));
    }

    // ------------------------------------------------------------------ mercenary orders

    public Order getOrder() {
        return order;
    }

    public UUID getOwnerId() {
        return ownerId;
    }

    public Vec3 getAnchor() {
        return anchor;
    }

    public Vec3 getSlot() {
        return slot;
    }

    /** Direction the bot looks in while it holds its slot (all bots of a formation share it). */
    public float getSlotYaw() {
        return slotYaw;
    }

    public int getFormIndex() {
        return formIndex;
    }

    public int getFormCount() {
        return formCount;
    }

    /** The player who gave the last order (null if offline / in another dimension). */
    public Player getCommander() {
        return commanderId == null ? null : this.level().getPlayerByUUID(commanderId);
    }

    public void orderFollow(Player commander, int index, int count) {
        this.order = Order.FOLLOW;
        this.commanderId = commander.getUUID();
        this.slot = null;
        this.formIndex = index;
        this.formCount = Math.max(1, count);
    }

    public void orderWander() {
        this.order = Order.WANDER;
        this.anchor = this.position();
        this.slot = null;
    }

    public void orderStop(Player commander, Vec3 slot, float facingYaw) {
        this.order = Order.STOP;
        this.commanderId = commander.getUUID();
        this.slot = slot;
        this.slotYaw = facingYaw;
        this.setTarget(null);
    }

    /** Centre of the area a bot with an order may fight in (null = no limit). */
    private Vec3 leashCenter() {
        return switch (order) {
            case FOLLOW -> {
                Player commander = getCommander();
                yield commander == null ? null : commander.position();
            }
            case STOP -> slot != null ? slot : this.position();
            case WANDER -> anchor;
            case IDLE -> null;
        };
    }

    private boolean outsideLeash(LivingEntity target) {
        Vec3 center = leashCenter();
        return center != null && target.distanceToSqr(center) > 24.0D * 24.0D;
    }

    // ------------------------------------------------------------------ skin / name

    public String getSkinName() {
        return this.getEntityData().get(DATA_SKIN);
    }

    public void setSkinName(String skin) {
        this.getEntityData().set(DATA_SKIN, skin == null || skin.isBlank() ? "steve" : skin);
    }

    public void setNick(String nick) {
        this.nick = nick == null ? "" : nick.trim();
        refreshLabel();
    }

    public void refreshLabel() {
        String base = nick.isEmpty() ? "PvP 봇 · " + difficulty.id : nick;
        String text = team.isEmpty() ? base : "[" + team + "] " + base;
        this.setCustomName(Component.literal(text));
        this.setCustomNameVisible(true);
    }

    // ------------------------------------------------------------------ teams (vanilla scoreboard teams)

    public String getTeamName() {
        return this.team;
    }

    public void joinTeam(String name) {
        Scoreboard sb = this.level().getScoreboard();
        PlayerTeam pt = sb.getPlayerTeam(name);
        if (pt == null) {
            pt = sb.addPlayerTeam(name);
            pt.setAllowFriendlyFire(false);
        }
        sb.addPlayerToTeam(this.getScoreboardName(), pt);
        this.team = name;
        refreshLabel();
    }

    public void leaveTeam() {
        Scoreboard sb = this.level().getScoreboard();
        PlayerTeam current = sb.getPlayersTeam(this.getScoreboardName());
        if (current != null) {
            sb.removePlayerFromTeam(this.getScoreboardName(), current);
        }
        this.team = "";
        refreshLabel();
    }

    /** Called after someone changed the bot's team with /team or /pvpbot team. */
    public void syncTeamFromScoreboard() {
        String current = this.getTeam() != null ? this.getTeam().getName() : "";
        if (!current.equals(this.team)) {
            this.team = current;
            refreshLabel();
        }
    }

    /** Scoreboard membership of non-player entities is wiped when they unload, so put the bot back. */
    private void restoreTeam() {
        if (team.isEmpty() || this.getTeam() != null) {
            return;
        }
        Scoreboard sb = this.level().getScoreboard();
        PlayerTeam pt = sb.getPlayerTeam(team);
        if (pt != null) {
            sb.addPlayerToTeam(this.getScoreboardName(), pt);
        } else {
            team = "";
            refreshLabel();
        }
    }

    // ------------------------------------------------------------------ targeting

    public boolean isAllyOf(net.minecraft.world.entity.Entity e) {
        if (e == this) {
            return true;
        }
        if (e instanceof BotEntity other && mode != BotMode.TEAM && mode == other.mode
                && Objects.equals(ownerId, other.ownerId)) {
            return true;
        }
        return this.isAlliedTo(e);
    }

    public boolean isValidTarget(LivingEntity e) {
        if (e == this || !e.isAlive() || isAllyOf(e)) {
            return false;
        }
        if (e instanceof Player player) {
            if (player.isCreative() || player.isSpectator()) {
                return false;
            }
            return mode != BotMode.OWNER || player.getUUID().equals(ownerId);
        }
        if (e instanceof BotEntity) {
            return mode == BotMode.TEAM; // team bots may fight any bot that is not on their team
        }
        // Team bots fight anything their team picked a fight with (mobs, animals, ...), except armor stands.
        return mode == BotMode.TEAM && !(e instanceof ArmorStand);
    }

    private boolean isAutoHostile(LivingEntity e) {
        if (!isValidTarget(e)) {
            return false;
        }
        return switch (mode) {
            case OWNER -> true; // isValidTarget already limits this to the owner
            case ALL -> e instanceof Player;
            case TEAM -> e.getTeam() != null; // members of other teams (team mates are filtered out already)
        };
    }

    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (!teamRestored) {
            teamRestored = true;
            restoreTeam();
        }
        if (this.tickCount % 20 == 0) {
            syncTeamFromScoreboard();
        }
        if ((this.tickCount + this.getId()) % 8 == 0) {
            retarget();
        }
        tickTotem();
        tickWebs();
        tickWaterEscape();
    }

    private void retarget() {
        LivingEntity current = this.getTarget();
        if (current != null && (!isValidTarget(current) || this.distanceToSqr(current) > 48.0D * 48.0D
                || outsideLeash(current))) {
            this.setTarget(null);
            current = null;
        }

        if (order == Order.STOP) {
            // holding position: only defend against whoever is hitting us
            LivingEntity attacker = this.getLastHurtByMob();
            if (current == null && attacker != null && this.tickCount - this.getLastHurtByMobTimestamp() < 100
                    && isValidTarget(attacker) && !outsideLeash(attacker)) {
                this.setTarget(attacker);
            }
            return;
        }

        if (mode != BotMode.OWNER) {
            LivingEntity assist = findAssistTarget();
            if (assist != null && assist != current && !outsideLeash(assist)) {
                if (current == null || (this.tickCount - lastSwitchTick > 40
                        && this.distanceToSqr(assist) < this.distanceToSqr(current))) {
                    this.setTarget(assist);
                    lastSwitchTick = this.tickCount;
                    return;
                }
            }
        }
        if (current != null) {
            return;
        }

        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : this.level().getEntitiesOfClass(LivingEntity.class,
                this.getBoundingBox().inflate(32.0D), e -> isAutoHostile(e) && !outsideLeash(e))) {
            double d = this.distanceToSqr(e);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        if (best != null) {
            this.setTarget(best);
            lastSwitchTick = this.tickCount;
        }
    }

    /** Whoever hit me, whoever a team mate hit, and whoever hit a team mate. */
    private LivingEntity findAssistTarget() {
        LivingEntity attacker = this.getLastHurtByMob();
        if (attacker != null && this.tickCount - this.getLastHurtByMobTimestamp() < 100 && isValidTarget(attacker)) {
            return attacker;
        }
        if (this.getTeam() == null) {
            return null;
        }

        List<LivingEntity> near = this.level().getEntitiesOfClass(LivingEntity.class,
                this.getBoundingBox().inflate(32.0D),
                e -> e != this);
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : near) {
            LivingEntity candidate = null;
            LivingEntity hitBy = e.getLastHurtByMob();
            boolean recent = hitBy != null && e.tickCount - e.getLastHurtByMobTimestamp() < 100;
            if (isAllyOf(e)) {
                // a team mate was attacked -> go after the attacker
                if (recent && isValidTarget(hitBy)) {
                    candidate = hitBy;
                }
            } else if (isValidTarget(e)) {
                // a team mate attacked this one -> help
                if (recent && isAllyOf(hitBy)) {
                    candidate = e;
                }
            }
            if (candidate != null) {
                double d = this.distanceToSqr(candidate);
                if (d < bestDist) {
                    bestDist = d;
                    best = candidate;
                }
            }
        }
        return best;
    }

    // ------------------------------------------------------------------ setup

    public void configure(BotMode mode, UUID owner, String teamName, BotDifficulty difficulty, BotKit kit,
                          String nick) {
        this.mode = mode;
        this.ownerId = owner;
        this.nick = nick == null ? "" : nick.trim();
        applyDifficulty(difficulty);
        equip(kit);
        if (mode == BotMode.TEAM && teamName != null && !teamName.isEmpty()) {
            joinTeam(teamName);
        } else {
            this.team = "";
        }
        this.teamRestored = true;
        refreshLabel();
        this.setHealth(this.getMaxHealth());
    }

    public void changeKit(BotKit kit) {
        equip(kit);
    }

    private void applyDifficulty(BotDifficulty difficulty) {
        this.difficulty = difficulty;
        AttributeInstance speed = this.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.setBaseValue(BASE_SPEED * difficulty.speedScale);
        }
    }

    private void equip(BotKit kit) {
        this.kit = kit;
        this.busyTicks = 0;
        this.pendingEffects = null;
        this.totemEquipped = false;

        for (EquipmentSlot slot : SLOTS) {
            this.setItemSlot(slot, ItemStack.EMPTY);
        }

        this.swordStack = stackOf(kit.sword());
        this.axeStack = stackOf(kit.axe());
        this.maceStack = stackOf(kit.mace());
        this.weapon = Weapon.SWORD;
        this.shieldKit = kit.hasShield();
        this.gapples = kit.gapples;
        this.healPotions = kit.healPotions;
        this.pearls = kit.pearls;
        this.pendingBuffs = kit.buffs;
        this.totems = kit.totems;
        this.webs = kit.cobwebs;
        this.windCharges = kit.windCharges;
        this.waterBuckets = kit.waterBuckets;
        this.stuckTicks = 0;
        this.waterCooldown = 0;

        ItemStack main = currentWeaponStack();
        if (!main.isEmpty()) {
            this.setItemSlot(EquipmentSlot.MAINHAND, main);
        }
        if (kit.helmet() != null) {
            this.setItemSlot(EquipmentSlot.HEAD, new ItemStack(kit.helmet()));
            this.setItemSlot(EquipmentSlot.CHEST, new ItemStack(kit.chestplate()));
            this.setItemSlot(EquipmentSlot.LEGS, new ItemStack(kit.leggings()));
            this.setItemSlot(EquipmentSlot.FEET, new ItemStack(kit.boots()));
        }
        if (shieldKit) {
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD));
        }

        // Bots never drop their gear.
        for (EquipmentSlot slot : SLOTS) {
            this.setDropChance(slot, 0.0F);
        }
    }

    private static ItemStack stackOf(Item item) {
        return item == null ? ItemStack.EMPTY : new ItemStack(item);
    }

    // ------------------------------------------------------------------ accessors

    public BotDifficulty getBotDifficulty() {
        return difficulty;
    }

    public BotMode getBotMode() {
        return mode;
    }

    public BotKit getBotKit() {
        return kit;
    }

    public int getGapples() {
        return gapples;
    }

    public int getHealPotions() {
        return healPotions;
    }

    public int getPearls() {
        return pearls;
    }

    public int getTotems() {
        return totems;
    }

    public int getWebs() {
        return webs;
    }

    public int getWindCharges() {
        return windCharges;
    }

    public int getWaterBuckets() {
        return waterBuckets;
    }

    public boolean hasMace() {
        return !maceStack.isEmpty();
    }

    public boolean hasPendingBuffs() {
        return pendingBuffs != 0;
    }

    public boolean isBusy() {
        return busyTicks > 0;
    }

    /**
     * Moves the bot like a player pressing W/A/S/D. Directions that lead into a wall or off a ledge/into lava are
     * replaced by a safe one. Returns false when the requested direction was not safe.
     */
    public boolean strafe(float forward, float right, double speed) {
        boolean ok = true;
        if (!isStepSafe(forward, right)) {
            ok = false;
            if (right != 0.0F && isStepSafe(forward, -right)) {
                right = -right;
            } else if (isStepSafe(forward, 0.0F)) {
                right = 0.0F;
            } else if (isStepSafe(0.0F, right)) {
                forward = 0.0F;
            } else {
                forward = 0.0F;
                right = 0.0F;
            }
        }
        this.botMove.strafeAt(forward, right, speed);
        return ok;
    }

    public boolean isStepSafe(float forward, float right) {
        if (forward == 0.0F && right == 0.0F) {
            return true;
        }
        float yaw = this.getYRot() * Mth.DEG_TO_RAD;
        double sin = Mth.sin(yaw);
        double cos = Mth.cos(yaw);
        double dx = right * cos - forward * sin;
        double dz = forward * cos + right * sin;
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 1.0E-4D) {
            return true;
        }
        dx /= len;
        dz /= len;

        Level lvl = this.level();
        BlockPos feet = BlockPos.containing(this.getX() + dx, this.getY() + 0.1D, this.getZ() + dz);
        if (isSolid(lvl, feet) && isSolid(lvl, feet.above())) {
            return false; // wall
        }
        for (int i = 1; i <= 3; i++) {
            BlockPos below = feet.below(i);
            BlockState state = lvl.getBlockState(below);
            if (state.getFluidState().is(FluidTags.LAVA)) {
                return false;
            }
            if (!state.getCollisionShape(lvl, below).isEmpty() || !state.getFluidState().isEmpty()) {
                return true;
            }
        }
        return false; // a hole deeper than 3 blocks
    }

    private static boolean isSolid(Level lvl, BlockPos pos) {
        return !lvl.getBlockState(pos).getCollisionShape(lvl, pos).isEmpty();
    }

    /** True if the bot has {@code blocks} free blocks above its head (needed for the wind burst). */
    public boolean hasHeadroom(int blocks) {
        for (int i = 2; i <= blocks; i++) {
            BlockPos pos = this.blockPosition().above(i);
            if (isSolid(this.level(), pos)) {
                return false;
            }
        }
        return true;
    }

    /** Ticks between attacks for the weapon currently held (like a player's attack cooldown). */
    public int getAttackDelayTicks() {
        double speed = Math.max(this.getAttributeValue(Attributes.ATTACK_SPEED), 0.5D);
        return (int) Math.ceil(20.0D / speed);
    }

    // ------------------------------------------------------------------ shield

    public boolean hasShield() {
        return shieldKit && this.getOffhandItem().is(Items.SHIELD);
    }

    public void raiseShield() {
        if (isBusy() || this.isUsingItem() || !hasShield()) {
            return;
        }
        this.startUsingItem(InteractionHand.OFF_HAND);
    }

    public void lowerShield() {
        if (!isBusy() && this.isUsingItem() && this.getUsedItemHand() == InteractionHand.OFF_HAND) {
            this.stopUsingItem();
        }
    }

    // ------------------------------------------------------------------ totem

    /**
     * Keeps a totem in the off hand when it matters. Vanilla itself consumes the totem and saves the bot from
     * dying; here we only move the totem into the off hand (and the shield back afterwards).
     */
    private void tickTotem() {
        if (totemEquipped && !this.getOffhandItem().is(Items.TOTEM_OF_UNDYING)) {
            totemEquipped = false; // it just popped
            if (totems > 0) {
                totems--;
            }
        }

        float hp = this.getHealth() / this.getMaxHealth();
        boolean want = totems > 0 && (!shieldKit
                || hp <= difficulty.totemHp
                || (totemEquipped && hp < 0.85F));

        if (want && !totemEquipped) {
            if (this.isUsingItem() && this.getUsedItemHand() == InteractionHand.OFF_HAND) {
                this.stopUsingItem();
            }
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            totemEquipped = true;
        } else if (!want && totemEquipped) {
            this.setItemSlot(EquipmentSlot.OFFHAND, shieldKit ? new ItemStack(Items.SHIELD) : ItemStack.EMPTY);
            totemEquipped = false;
        } else if (!totemEquipped && shieldKit && this.getOffhandItem().isEmpty()) {
            this.setItemSlot(EquipmentSlot.OFFHAND, new ItemStack(Items.SHIELD)); // after the last totem popped
        }
    }

    // ------------------------------------------------------------------ weapon swap

    /** Swap between sword, axe (breaks shields) and mace. Returns true if the held item changed. */
    public boolean selectWeapon(Weapon wanted) {
        if (isBusy() || wanted == this.weapon || weaponStack(wanted).isEmpty()) {
            return false;
        }
        this.weapon = wanted;
        this.setItemSlot(EquipmentSlot.MAINHAND, weaponStack(wanted));
        return true;
    }

    private ItemStack weaponStack(Weapon w) {
        return switch (w) {
            case SWORD -> swordStack;
            case AXE -> axeStack;
            case MACE -> maceStack;
        };
    }

    private ItemStack currentWeaponStack() {
        ItemStack stack = weaponStack(weapon);
        if (stack.isEmpty()) {
            stack = !swordStack.isEmpty() ? swordStack : maceStack;
        }
        return stack;
    }

    // ------------------------------------------------------------------ eating / drinking / throwing

    public void startEating() {
        if (gapples <= 0 || isBusy()) {
            return;
        }
        gapples--;
        beginUse(new ItemStack(Items.GOLDEN_APPLE), null);
    }

    public void startDrinkingBuff() {
        if (pendingBuffs == 0 || isBusy()) {
            return;
        }
        Holder<Potion> potion;
        if ((pendingBuffs & 1) != 0) {
            pendingBuffs &= ~1;
            potion = Potions.STRONG_STRENGTH;
        } else if ((pendingBuffs & 2) != 0) {
            pendingBuffs &= ~2;
            potion = Potions.STRONG_SWIFTNESS;
        } else {
            pendingBuffs &= ~4;
            potion = Potions.FIRE_RESISTANCE;
        }
        PotionContents contents = new PotionContents(potion);
        ItemStack stack = new ItemStack(Items.POTION);
        stack.set(DataComponents.POTION_CONTENTS, contents);
        beginUse(stack, contents);
    }

    private void beginUse(ItemStack visual, PotionContents effects) {
        this.stopUsingItem(); // also lowers the shield
        this.getNavigation().stop();
        this.setItemSlot(EquipmentSlot.MAINHAND, visual);
        this.startUsingItem(InteractionHand.MAIN_HAND);
        this.busyTicks = 60; // safety timeout
        this.pendingEffects = effects;
    }

    private void tickConsumable() {
        if (busyTicks <= 0) {
            return;
        }
        busyTicks--;
        if (busyTicks == 0 || !this.isUsingItem()) {
            finishUse();
        }
    }

    private void finishUse() {
        this.busyTicks = 0;
        if (pendingEffects != null) {
            for (MobEffectInstance effect : pendingEffects.getAllEffects()) {
                this.addEffect(new MobEffectInstance(effect));
            }
            pendingEffects = null;
        }
        if (this.isUsingItem()) {
            this.stopUsingItem();
        }
        this.setItemSlot(EquipmentSlot.MAINHAND, currentWeaponStack());
    }

    /** Throws a splash potion of healing at the bot's own feet. */
    public void throwHealingPotion() {
        if (healPotions <= 0) {
            return;
        }
        healPotions--;
        ItemStack stack = new ItemStack(Items.SPLASH_POTION);
        stack.set(DataComponents.POTION_CONTENTS, new PotionContents(Potions.STRONG_HEALING));
        ThrownPotion potion = new ThrownPotion(this.level(), this);
        potion.setItem(stack);
        potion.shoot(0.0D, -1.0D, 0.0D, 0.5F, 0.0F);
        this.level().addFreshEntity(potion);
    }

    /** Throws an ender pearl towards the target to close a big gap. */
    public void throwPearlAt(LivingEntity target) {
        if (pearls <= 0) {
            return;
        }
        pearls--;
        ThrownEnderpearl pearl = new ThrownEnderpearl(this.level(), this);
        double dx = target.getX() - this.getX();
        double dz = target.getZ() - this.getZ();
        double dy = target.getEyeY() - pearl.getY();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        pearl.shoot(dx, dy + horizontal * 0.2D, dz, 1.6F, 1.0F);
        this.level().addFreshEntity(pearl);
        this.swing(InteractionHand.MAIN_HAND);
    }

    // ------------------------------------------------------------------ cobwebs

    /** Places a cobweb in an empty block (the web disappears again after 10 seconds). */
    public boolean placeWebAt(BlockPos pos) {
        if (webs <= 0 || !this.level().getBlockState(pos).isAir()) {
            return false;
        }
        this.level().setBlock(pos, Blocks.COBWEB.defaultBlockState(), 3);
        webs--;
        placedWebs.add(new Web(pos.immutable(), this.level().getGameTime() + 200L));
        this.swing(InteractionHand.MAIN_HAND);
        return true;
    }

    private void tickWebs() {
        if (placedWebs.isEmpty() || this.tickCount % 10 != 0) {
            return;
        }
        long now = this.level().getGameTime();
        Iterator<Web> it = placedWebs.iterator();
        while (it.hasNext()) {
            Web web = it.next();
            if (now >= web.expiresAt()) {
                removeWeb(web.pos());
                it.remove();
            }
        }
    }

    private void removeWeb(BlockPos pos) {
        if (this.level().getBlockState(pos).is(Blocks.COBWEB)) {
            this.level().removeBlock(pos, false);
        }
    }

    // ------------------------------------------------------------------ water bucket escape

    private boolean isStuckInWeb() {
        BlockPos pos = this.blockPosition();
        Level lvl = this.level();
        return lvl.getBlockState(pos).is(Blocks.COBWEB) || lvl.getBlockState(pos.above()).is(Blocks.COBWEB);
    }

    /**
     * Stuck in a cobweb: pour water at the feet (water washes cobwebs away), then pick the water up again.
     * The bucket is simulated: the bot holds a water bucket while doing it and gets it back afterwards.
     */
    private void tickWaterEscape() {
        Level lvl = this.level();

        if (waterPos != null) {
            if (--waterTicks <= 0) {
                if (lvl.getFluidState(waterPos).isSource()) {
                    lvl.setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
                }
                waterPos = null;
                waterBuckets++;
                waterCooldown = 40;
                if (!isBusy()) {
                    this.setItemSlot(EquipmentSlot.MAINHAND, currentWeaponStack());
                }
                this.swing(InteractionHand.MAIN_HAND);
            }
            return;
        }

        if (waterCooldown > 0) {
            waterCooldown--;
        }
        if (waterBuckets <= 0 || !difficulty.useWebs || isBusy() || waterCooldown > 0) {
            stuckTicks = 0;
            return;
        }
        if (!isStuckInWeb()) {
            stuckTicks = 0;
            return;
        }
        if (++stuckTicks < 6 || lvl.dimensionType().ultraWarm()) {
            return; // short reaction time (and no water in the Nether)
        }

        BlockPos feet = this.blockPosition();
        BlockPos head = feet.above();
        if (lvl.getBlockState(head).is(Blocks.COBWEB)) {
            lvl.removeBlock(head, false);
        }
        lvl.setBlock(feet, Blocks.WATER.defaultBlockState(), 3);
        waterPos = feet.immutable();
        waterTicks = 12;
        waterBuckets--;
        stuckTicks = 0;
        this.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.WATER_BUCKET));
        this.swing(InteractionHand.MAIN_HAND);
        if (lvl instanceof ServerLevel server) {
            server.sendParticles(ParticleTypes.SPLASH, this.getX(), this.getY() + 0.5D, this.getZ(),
                    20, 0.4D, 0.4D, 0.4D, 0.1D);
        }
    }

    @Override
    public void remove(Entity.RemovalReason reason) {
        if (!this.level().isClientSide
                && (reason == Entity.RemovalReason.KILLED || reason == Entity.RemovalReason.DISCARDED)) {
            if (waterPos != null && this.level().getFluidState(waterPos).isSource()) {
                this.level().setBlock(waterPos, Blocks.AIR.defaultBlockState(), 3);
            }
            waterPos = null;
            for (Web web : placedWebs) {
                removeWeb(web.pos());
            }
            placedWebs.clear();
        }
        super.remove(reason);
    }

    // ------------------------------------------------------------------ wind burst + mace smash

    /**
     * Simulated wind charge burst under the bot's feet: launches it ~7 blocks up. (It is not a real wind charge
     * entity, but the effect on the bot is the same: it flies up, then falls on the target with the mace.)
     */
    public void windBurst(LivingEntity target) {
        if (windCharges <= 0) {
            return;
        }
        windCharges--;
        selectWeapon(Weapon.MACE);
        double dx = target.getX() - this.getX();
        double dz = target.getZ() - this.getZ();
        double len = Math.max(Math.sqrt(dx * dx + dz * dz), 1.0E-4D);
        this.getNavigation().stop();
        this.setDeltaMovement(dx / len * 0.22D, 1.15D, dz / len * 0.22D);
        this.fallDistance = 0.0F;
        if (this.level() instanceof ServerLevel server) {
            server.sendParticles(ParticleTypes.CLOUD, this.getX(), this.getY(), this.getZ(),
                    24, 0.4D, 0.1D, 0.4D, 0.08D);
            server.sendParticles(ParticleTypes.POOF, this.getX(), this.getY(), this.getZ(),
                    10, 0.3D, 0.1D, 0.3D, 0.05D);
        }
        this.level().playSound(null, this.blockPosition(), SoundEvents.PLAYER_ATTACK_KNOCKBACK,
                SoundSource.HOSTILE, 1.0F, 1.4F);
    }

    /** Pushes the bot sideways in the air so it can steer towards the target during the combo. */
    public void steerToward(LivingEntity target, double accel, double maxSpeed) {
        double dx = target.getX() - this.getX();
        double dz = target.getZ() - this.getZ();
        double len = Math.sqrt(dx * dx + dz * dz);
        if (len < 0.3D) {
            return;
        }
        net.minecraft.world.phys.Vec3 mv = this.getDeltaMovement();
        double nx = mv.x + dx / len * accel;
        double nz = mv.z + dz / len * accel;
        double h = Math.sqrt(nx * nx + nz * nz);
        if (h > maxSpeed) {
            nx *= maxSpeed / h;
            nz *= maxSpeed / h;
        }
        this.setDeltaMovement(nx, mv.y, nz);
    }

    /** Mace smash with the vanilla damage formula (more fall height = more damage). */
    public boolean maceSmash(LivingEntity target) {
        float fall = this.fallDistance;
        float bonus;
        if (fall <= 1.5F) {
            bonus = 0.0F;
        } else if (fall <= 3.0F) {
            bonus = 4.0F * fall;
        } else if (fall <= 8.0F) {
            bonus = 12.0F + 2.0F * (fall - 3.0F);
        } else {
            bonus = 22.0F + (fall - 8.0F);
        }
        float base = (float) this.getAttributeValue(Attributes.ATTACK_DAMAGE);

        this.swing(InteractionHand.MAIN_HAND);
        boolean hit = this.doHurtTarget(target);
        if (hit && bonus > 0.0F) {
            // second hit inside the invulnerability window only deals the difference -> total = base + bonus
            target.hurt(this.damageSources().mobAttack(this), base + bonus);
            if (this.level() instanceof ServerLevel server) {
                server.sendParticles(ParticleTypes.CLOUD, target.getX(), target.getY(0.5D), target.getZ(),
                        20, 0.4D, 0.4D, 0.4D, 0.15D);
                server.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY(0.5D), target.getZ(),
                        16, 0.4D, 0.4D, 0.4D, 0.25D);
            }
            this.level().playSound(null, target.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                    SoundSource.HOSTILE, 1.2F, 0.7F);
        }
        this.fallDistance = 0.0F;
        return hit;
    }

    @Override
    public void aiStep() {
        super.aiStep();
        if (!this.level().isClientSide) {
            tickConsumable();
        }
    }

    // ------------------------------------------------------------------ save / load

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("BotMode", mode.name());
        tag.putString("BotDifficulty", difficulty.name());
        tag.putString("BotKit", kit.name());
        tag.putString("BotTeam", team);
        tag.putString("BotNick", nick);
        tag.putString("BotSkin", getSkinName());
        tag.putInt("BotGapples", gapples);
        tag.putInt("BotHealPotions", healPotions);
        tag.putInt("BotPearls", pearls);
        tag.putInt("BotBuffs", pendingBuffs);
        tag.putInt("BotTotems", totems);
        tag.putInt("BotWebs", webs);
        tag.putInt("BotWind", windCharges);
        tag.putInt("BotBuckets", waterBuckets);
        tag.putString("BotOrder", order.name());
        tag.putFloat("BotSlotYaw", slotYaw);
        tag.putInt("BotFormIndex", formIndex);
        tag.putInt("BotFormCount", formCount);
        if (commanderId != null) {
            tag.putUUID("BotCommander", commanderId);
        }
        if (anchor != null) {
            tag.putDouble("BotAnchorX", anchor.x);
            tag.putDouble("BotAnchorY", anchor.y);
            tag.putDouble("BotAnchorZ", anchor.z);
            tag.putBoolean("BotHasAnchor", true);
        }
        if (slot != null) {
            tag.putDouble("BotSlotX", slot.x);
            tag.putDouble("BotSlotY", slot.y);
            tag.putDouble("BotSlotZ", slot.z);
            tag.putBoolean("BotHasSlot", true);
        }
        if (ownerId != null) {
            tag.putUUID("BotOwner", ownerId);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.mode = readEnum(tag, "BotMode", BotMode.class, BotMode.OWNER);
        this.difficulty = readEnum(tag, "BotDifficulty", BotDifficulty.class, BotDifficulty.NORMAL);
        this.kit = readEnum(tag, "BotKit", BotKit.class, BotKit.IRON);
        this.team = tag.getString("BotTeam");
        this.nick = tag.getString("BotNick");
        if (tag.contains("BotSkin")) {
            setSkinName(tag.getString("BotSkin"));
        }
        this.ownerId = tag.hasUUID("BotOwner") ? tag.getUUID("BotOwner") : null;

        this.gapples = tag.getInt("BotGapples");
        this.healPotions = tag.getInt("BotHealPotions");
        this.pearls = tag.getInt("BotPearls");
        this.pendingBuffs = tag.getInt("BotBuffs");
        this.totems = tag.getInt("BotTotems");
        this.webs = tag.getInt("BotWebs");
        this.windCharges = tag.getInt("BotWind");
        this.waterBuckets = tag.getInt("BotBuckets");
        this.order = readEnum(tag, "BotOrder", Order.class, Order.IDLE);
        this.slotYaw = tag.getFloat("BotSlotYaw");
        this.formIndex = tag.getInt("BotFormIndex");
        this.formCount = Math.max(1, tag.getInt("BotFormCount"));
        this.commanderId = tag.hasUUID("BotCommander") ? tag.getUUID("BotCommander") : null;
        this.anchor = tag.getBoolean("BotHasAnchor")
                ? new Vec3(tag.getDouble("BotAnchorX"), tag.getDouble("BotAnchorY"), tag.getDouble("BotAnchorZ"))
                : null;
        this.slot = tag.getBoolean("BotHasSlot")
                ? new Vec3(tag.getDouble("BotSlotX"), tag.getDouble("BotSlotY"), tag.getDouble("BotSlotZ"))
                : null;

        this.shieldKit = kit.hasShield();
        this.swordStack = stackOf(kit.sword());
        this.axeStack = stackOf(kit.axe());
        this.maceStack = stackOf(kit.mace());
        this.weapon = Weapon.SWORD;
        this.busyTicks = 0;
        this.pendingEffects = null;
        this.totemEquipped = this.getOffhandItem().is(Items.TOTEM_OF_UNDYING);
        this.teamRestored = false;

        AttributeInstance speed = this.getAttribute(Attributes.MOVEMENT_SPEED);
        if (speed != null) {
            speed.setBaseValue(BASE_SPEED * difficulty.speedScale);
        }
        ItemStack main = currentWeaponStack();
        if (!main.isEmpty()) {
            this.setItemSlot(EquipmentSlot.MAINHAND, main);
        }
    }

    private static <E extends Enum<E>> E readEnum(CompoundTag tag, String key, Class<E> type, E fallback) {
        try {
            return Enum.valueOf(type, tag.getString(key));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
