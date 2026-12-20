package com.pvpbot;

import java.util.EnumSet;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * PvP brain. Techniques used:
 * - chase + circle strafing, spacing control (never strafes off a ledge or into a wall)
 * - weapon cooldown aware hits (attack speed of the held weapon)
 * - jump crits (hit while falling for 1.5x damage)
 * - sprint hits for extra knockback, w-tap (sprint reset) and s-tap (back-step) after hits
 * - shield blocking when the target is about to hit
 * - swapping to an axe to break a blocking target's shield
 * - eating golden apples, splash-healing at low health, pre-fight buff potions
 * - ender pearls to close large gaps
 * - totem of undying in the off hand when health is low
 * - cobweb under the target
 * - wind burst + mace smash combo
 */
public class PvpBotCombatGoal extends Goal {
    private final BotEntity bot;

    private int attackCooldown;
    private int strafeTicks;
    private int strafeDir = 1;
    private int repathTicks;
    private int shieldTicks;
    private int shieldWait;
    private int retreatTicks;
    private int wTapTicks;
    private int utilityCooldown;
    private int pearlCooldown;
    private int axeTicks;
    private boolean plannedCrit;
    private boolean jumpedForCrit;
    private int critWait;

    private int comboState;     // 0 = idle, 1 = in the air
    private int comboTicks;
    private int comboCooldown;
    private int webCooldown;

    private int hitDelay;       // ticks between the arm swing and the damage landing
    private boolean hitCrit;

    public PvpBotCombatGoal(BotEntity bot) {
        this.bot = bot;
        this.setFlags(EnumSet.of(Goal.Flag.MOVE, Goal.Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        LivingEntity target = bot.getTarget();
        return target != null && target.isAlive();
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        bot.setAggressive(true);
        attackCooldown = 12;
        repathTicks = 0;
        strafeTicks = 0;
        shieldTicks = 0;
        shieldWait = 0;
        retreatTicks = 0;
        wTapTicks = 0;
        utilityCooldown = 0;
        pearlCooldown = 60;
        axeTicks = 0;
        jumpedForCrit = false;
        critWait = 0;
        comboState = 0;
        comboTicks = 0;
        comboCooldown = 40;
        webCooldown = 40;
        hitDelay = 0;
        plannedCrit = bot.getRandom().nextFloat() < bot.getBotDifficulty().critChance;
    }

    @Override
    public void stop() {
        bot.setAggressive(false);
        bot.setSprinting(false);
        bot.getNavigation().stop();
        bot.setZza(0.0F);
        bot.setXxa(0.0F);
        bot.lowerShield();
        bot.selectWeapon(BotEntity.Weapon.SWORD);
        comboState = 0;
        hitDelay = 0;
    }

    @Override
    public void tick() {
        LivingEntity target = bot.getTarget();
        if (target == null) {
            return;
        }
        BotDifficulty diff = bot.getBotDifficulty();

        bot.getLookControl().setLookAt(target, 30.0F, 30.0F);

        if (attackCooldown > 0) {
            attackCooldown--;
        }
        if (utilityCooldown > 0) {
            utilityCooldown--;
        }
        if (pearlCooldown > 0) {
            pearlCooldown--;
        }
        if (retreatTicks > 0) {
            retreatTicks--;
        }
        if (wTapTicks > 0) {
            wTapTicks--;
        }
        if (comboCooldown > 0) {
            comboCooldown--;
        }
        if (webCooldown > 0) {
            webCooldown--;
        }
        if (--strafeTicks <= 0) {
            strafeTicks = 12 + bot.getRandom().nextInt(25);
            strafeDir = bot.getRandom().nextBoolean() ? 1 : -1;
        }

        double dist = distanceToHitbox(target);
        float hp = bot.getHealth() / bot.getMaxHealth();

        // The damage of a swing lands 2 ticks after the arm starts moving.
        if (hitDelay > 0 && --hitDelay == 0 && dist <= diff.reach + 0.6D) {
            landHit(target, diff, hitCrit);
        }

        // Eating or drinking: back away from the fight until it is done.
        if (bot.isBusy()) {
            bot.lookAt(target, 30.0F, 30.0F);
            bot.getNavigation().stop();
            bot.setSprinting(false);
            if (!bot.strafe(-0.9F, 0.4F * strafeDir, 0.9D)) {
                strafeDir = -strafeDir;
            }
            return;
        }

        // Weapon choice: axe breaks shields, mace only while smashing down.
        if (diff.smart && target.isBlocking()) {
            axeTicks = 30;
        }
        if (axeTicks > 0) {
            axeTicks--;
        }
        BotEntity.Weapon wanted = BotEntity.Weapon.SWORD;
        if (comboState != 0) {
            wanted = BotEntity.Weapon.MACE;
        } else if (diff.smart && axeTicks > 0) {
            wanted = BotEntity.Weapon.AXE;
        }
        if (bot.selectWeapon(wanted)) {
            attackCooldown = Math.max(attackCooldown, 4);
        }

        // Wind burst + mace combo in progress.
        if (comboState != 0) {
            runCombo(target, dist, diff);
            return;
        }

        // Survival and buffs.
        if (utilityCooldown <= 0 && useUtilities(dist, hp, diff)) {
            return;
        }

        if (canStartCombo(target, diff)) {
            startCombo(target);
            return;
        }

        // Ender pearl to close a big gap.
        if (diff.smart && pearlCooldown <= 0 && bot.getPearls() > 0
                && dist > 14.0D && dist < 32.0D && bot.hasLineOfSight(target)) {
            bot.throwPearlAt(target);
            pearlCooldown = 200;
        }

        handleShield(target, dist, diff);
        tryWeb(target, dist, diff);
        move(target, dist, diff);
        tryAttack(target, dist, diff);
    }

    // ------------------------------------------------------------------ mace combo

    private boolean canStartCombo(LivingEntity target, BotDifficulty diff) {
        if (!diff.canCombo || !bot.hasMace() || bot.getWindCharges() <= 0 || comboCooldown > 0) {
            return false;
        }
        if (!bot.onGround() || bot.isBusy() || target.isBlocking()) {
            return false;
        }
        if (bot.getHealth() < bot.getMaxHealth() * 0.3F || !bot.hasHeadroom(7)) {
            return false;
        }
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        double horizontal = Math.sqrt(dx * dx + dz * dz);
        return horizontal >= 2.0D && horizontal <= 7.0D && bot.hasLineOfSight(target);
    }

    private void startCombo(LivingEntity target) {
        bot.lowerShield();
        bot.setSprinting(false);
        hitDelay = 0;
        bot.windBurst(target);
        comboState = 1;
        comboTicks = 0;
    }

    private void runCombo(LivingEntity target, double dist, BotDifficulty diff) {
        comboTicks++;
        bot.lookAt(target, 60.0F, 60.0F);
        bot.lowerShield();
        bot.steerToward(target, 0.05D, 0.30D);

        boolean falling = bot.getDeltaMovement().y < 0.0D;
        if (falling && bot.fallDistance > 1.5F && dist <= diff.reach + 0.5D && bot.hasLineOfSight(target)) {
            bot.maceSmash(target);
            endCombo(140);
            return;
        }
        if ((bot.onGround() && comboTicks > 5) || comboTicks > 90 || bot.isInWater()) {
            endCombo(80);
        }
    }

    private void endCombo(int cooldown) {
        comboState = 0;
        comboCooldown = cooldown;
        attackCooldown = Math.max(attackCooldown, 10);
    }

    // ------------------------------------------------------------------ cobwebs

    private void tryWeb(LivingEntity target, double dist, BotDifficulty diff) {
        if (!diff.useWebs || webCooldown > 0 || bot.getWebs() <= 0) {
            return;
        }
        if (dist < 2.0D || dist > 5.0D || !target.onGround() || !bot.hasLineOfSight(target)) {
            return;
        }
        if (bot.placeWebAt(target.blockPosition())) {
            webCooldown = 160;
        }
    }

    // ------------------------------------------------------------------ utilities

    /** Returns true if the bot started eating or drinking (so the rest of this tick is skipped). */
    private boolean useUtilities(double dist, float hp, BotDifficulty diff) {
        if (diff.smart && hp <= 0.35F && bot.getHealPotions() > 0) {
            bot.throwHealingPotion();
            utilityCooldown = 15;
            return false; // instant action, keep fighting
        }
        boolean recentlyAte = bot.getAbsorptionAmount() > 0.0F && hp > 0.3F;
        if (hp <= 0.55F && bot.getGapples() > 0 && !recentlyAte && (dist > 3.5D || hp <= 0.3F)) {
            bot.startEating();
            utilityCooldown = 25;
            return true;
        }
        if (bot.hasPendingBuffs() && dist > 7.0D) {
            bot.startDrinkingBuff();
            utilityCooldown = 10;
            return true;
        }
        return false;
    }

    // ------------------------------------------------------------------ shield

    private void handleShield(LivingEntity target, double dist, BotDifficulty diff) {
        if (!bot.hasShield()) {
            return;
        }
        if (shieldTicks > 0) {
            shieldTicks--;
            if (shieldTicks == 0) {
                bot.lowerShield();
            }
            return;
        }
        if (shieldWait > 0) {
            shieldWait--;
            return;
        }
        if (dist <= diff.reach + 2.0D && isThreatening(target)) {
            shieldWait = 10;
            if (bot.getRandom().nextFloat() < diff.blockChance) {
                shieldTicks = 8 + bot.getRandom().nextInt(12);
                bot.raiseShield();
            }
        }
    }

    private boolean isThreatening(LivingEntity target) {
        if (target instanceof Player player) {
            return player.getAttackStrengthScale(0.0F) > 0.85F;
        }
        return target.swinging;
    }

    // ------------------------------------------------------------------ movement

    private void move(LivingEntity target, double dist, BotDifficulty diff) {
        boolean retreating = retreatTicks > 0;
        boolean tapping = wTapTicks > 0;

        if (dist > diff.reach + 1.0D && !retreating) {
            // Far away: run at the target.
            bot.setSprinting(!tapping);
            if (--repathTicks <= 0) {
                repathTicks = 4 + bot.getRandom().nextInt(4);
                bot.getNavigation().moveTo(target, 1.0D);
            }
        } else {
            // In range: face the target and circle-strafe, keeping a hitting distance.
            // (Strafe directions are relative to the body, so the body has to face the target.)
            bot.lookAt(target, 40.0F, 40.0F);
            bot.getNavigation().stop();
            bot.setSprinting(!tapping && !retreating && (diff.smart || dist > diff.reach + 0.5D));
            float forward;
            if (retreating) {
                forward = -0.7F;
            } else if (dist > diff.reach - 0.6D) {
                forward = 0.8F;
            } else if (dist < 1.0D) {
                forward = -0.6F;
            } else {
                forward = 0.0F;
            }
            if (!bot.strafe(forward, 0.6F * strafeDir, 1.0D)) {
                strafeDir = -strafeDir;
            }
        }
    }

    // ------------------------------------------------------------------ attacking

    private void tryAttack(LivingEntity target, double dist, BotDifficulty diff) {
        // Start the jump a little early so we are falling when the cooldown is ready.
        if (plannedCrit && !jumpedForCrit && bot.onGround()
                && attackCooldown <= 9 && dist <= diff.reach + 1.0D) {
            bot.getJumpControl().jump();
            jumpedForCrit = true;
        }

        if (attackCooldown > 0 || dist > diff.reach || !bot.hasLineOfSight(target) || !isFacing(target)) {
            return;
        }

        if (!plannedCrit) {
            attack(target, diff, false);
            return;
        }

        critWait++;
        if (critWait > 25) {
            attack(target, diff, false); // could not line up a crit, just hit
        } else if (!bot.onGround() && bot.fallDistance > 0.0F && bot.getDeltaMovement().y < 0.0D) {
            attack(target, diff, true);
        } else if (bot.onGround() && !jumpedForCrit) {
            bot.getJumpControl().jump();
            jumpedForCrit = true;
        }
    }

    /** Starts a swing: the arm moves now, the damage follows 2 ticks later (see landHit). */
    private void attack(LivingEntity target, BotDifficulty diff, boolean crit) {
        bot.lowerShield();
        shieldTicks = 0;
        shieldWait = Math.max(shieldWait, 8);
        bot.swing(InteractionHand.MAIN_HAND);
        hitDelay = 2;
        hitCrit = crit;

        attackCooldown = bot.getAttackDelayTicks() + diff.extraDelay + bot.getRandom().nextInt(3);
        plannedCrit = bot.getRandom().nextFloat() < diff.critChance;
        jumpedForCrit = false;
        critWait = 0;
    }

    private boolean isFacing(LivingEntity target) {
        double dx = target.getX() - bot.getX();
        double dz = target.getZ() - bot.getZ();
        float wanted = (float) (Mth.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
        return Math.abs(Mth.wrapDegrees(wanted - bot.getYRot())) < 45.0F;
    }

    private void landHit(LivingEntity target, BotDifficulty diff, boolean crit) {
        boolean hit = false;
        if (bot.getRandom().nextFloat() >= diff.missChance) {
            float base = (float) bot.getAttributeValue(Attributes.ATTACK_DAMAGE);

            // Sprint hits knock back further.
            AttributeInstance knockback = bot.getAttribute(Attributes.ATTACK_KNOCKBACK);
            if (knockback != null) {
                knockback.setBaseValue(bot.isSprinting() ? 1.0D : 0.0D);
            }

            hit = bot.doHurtTarget(target);

            if (hit && crit) {
                // A second, larger hit inside the invulnerability window only deals the difference,
                // so the total becomes 1.5x - exactly like a vanilla critical hit.
                target.hurt(bot.damageSources().mobAttack(bot), base * 1.5F);
                if (bot.level() instanceof ServerLevel server) {
                    server.sendParticles(ParticleTypes.CRIT, target.getX(), target.getY(0.5D), target.getZ(),
                            12, 0.3D, 0.3D, 0.3D, 0.2D);
                }
                bot.level().playSound(null, target.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                        SoundSource.HOSTILE, 1.0F, 1.0F);
            }
        }

        if (hit && diff.smart) {
            wTapTicks = 4; // sprint reset
            if (bot.getRandom().nextFloat() < 0.4F) {
                retreatTicks = 6 + bot.getRandom().nextInt(6); // s-tap / back-step
            }
        }

    }

    /** Distance from the bot's eyes to the closest point of the target's hitbox. */
    private double distanceToHitbox(LivingEntity target) {
        Vec3 eye = bot.getEyePosition();
        AABB box = target.getBoundingBox();
        double dx = Math.max(Math.max(box.minX - eye.x, 0.0D), eye.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - eye.y, 0.0D), eye.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - eye.z, 0.0D), eye.z - box.maxZ);
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
