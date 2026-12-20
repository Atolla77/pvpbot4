package com.pvpbot;

import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

public enum BotKit {
    // buffs bit mask: 1 = strength, 2 = speed, 4 = fire resistance
    //          id         gapples heal pearls buffs totems webs wind buckets
    NONE("none",           0, 0, 0, 0, 0, 0,  0, 0),
    IRON("iron",           2, 0, 0, 0, 0, 0,  0, 0),
    DIAMOND("diamond",     4, 2, 0, 1, 1, 3,  0, 1),
    NETHERITE("netherite", 6, 4, 2, 7, 2, 5,  0, 1),
    MACE("mace",           4, 3, 0, 1, 2, 3, 64, 1);

    public static final int BUFF_STRENGTH = 1;
    public static final int BUFF_SPEED = 2;
    public static final int BUFF_FIRE = 4;

    public final String id;
    public final int gapples;
    public final int healPotions;
    public final int pearls;
    /** Bit mask of potions the bot drinks before the fight. */
    public final int buffs;
    public final int totems;
    public final int cobwebs;
    public final int windCharges;
    /** Water buckets: used to wash away cobwebs the bot is stuck in. */
    public final int waterBuckets;

    BotKit(String id, int gapples, int healPotions, int pearls, int buffs, int totems, int cobwebs,
           int windCharges, int waterBuckets) {
        this.id = id;
        this.gapples = gapples;
        this.healPotions = healPotions;
        this.pearls = pearls;
        this.buffs = buffs;
        this.totems = totems;
        this.cobwebs = cobwebs;
        this.windCharges = windCharges;
        this.waterBuckets = waterBuckets;
    }

    public boolean hasShield() {
        return this != NONE && this != MACE;
    }

    public Item sword() {
        return switch (this) {
            case IRON -> Items.IRON_SWORD;
            case DIAMOND -> Items.DIAMOND_SWORD;
            case NETHERITE, MACE -> Items.NETHERITE_SWORD;
            case NONE -> null;
        };
    }

    public Item axe() {
        return switch (this) {
            case IRON -> Items.IRON_AXE;
            case DIAMOND -> Items.DIAMOND_AXE;
            case NETHERITE, MACE -> Items.NETHERITE_AXE;
            case NONE -> null;
        };
    }

    public Item mace() {
        return this == MACE ? Items.MACE : null;
    }

    public Item helmet() {
        return switch (this) {
            case IRON -> Items.IRON_HELMET;
            case DIAMOND -> Items.DIAMOND_HELMET;
            case NETHERITE, MACE -> Items.NETHERITE_HELMET;
            case NONE -> null;
        };
    }

    public Item chestplate() {
        return switch (this) {
            case IRON -> Items.IRON_CHESTPLATE;
            case DIAMOND -> Items.DIAMOND_CHESTPLATE;
            case NETHERITE, MACE -> Items.NETHERITE_CHESTPLATE;
            case NONE -> null;
        };
    }

    public Item leggings() {
        return switch (this) {
            case IRON -> Items.IRON_LEGGINGS;
            case DIAMOND -> Items.DIAMOND_LEGGINGS;
            case NETHERITE, MACE -> Items.NETHERITE_LEGGINGS;
            case NONE -> null;
        };
    }

    public Item boots() {
        return switch (this) {
            case IRON -> Items.IRON_BOOTS;
            case DIAMOND -> Items.DIAMOND_BOOTS;
            case NETHERITE, MACE -> Items.NETHERITE_BOOTS;
            case NONE -> null;
        };
    }

    public static BotKit byId(String id) {
        for (BotKit k : values()) {
            if (k.id.equalsIgnoreCase(id)) {
                return k;
            }
        }
        return null;
    }
}
