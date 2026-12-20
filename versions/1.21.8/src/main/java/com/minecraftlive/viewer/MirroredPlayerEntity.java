package com.minecraftlive.viewer;

import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.EquipmentEntry;
import com.mojang.authlib.GameProfile;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Optional;
import java.util.function.Supplier;

public final class MirroredPlayerEntity extends RemotePlayer {
    private static final double SNAP_DISTANCE_SQR = 32.0D * 32.0D;

    private Supplier<PlayerSkin> skinSupplier;
    private boolean hiddenAsFollowedHost = false;
    private boolean hasAppliedSkinTexture = false;

    public MirroredPlayerEntity(ClientLevel level, GameProfile profile, boolean hasSkinTexture) {
        super(level, profile);
        this.hasAppliedSkinTexture = hasSkinTexture;
        this.skinSupplier = Minecraft.getInstance().getSkinManager().lookupInsecure(profile);
        this.setNoGravity(true);
        this.setInvulnerable(true);
        this.setSilent(true);
        this.noPhysics = true;
    }

    public boolean hasAppliedSkinTexture() {
        return hasAppliedSkinTexture;
    }

    public void updateProfileSkin(GameProfile profile, boolean hasSkinTexture) {
        this.skinSupplier = Minecraft.getInstance().getSkinManager().lookupInsecure(profile);
        this.hasAppliedSkinTexture = hasSkinTexture;
    }

    public void setHiddenAsFollowedHost(boolean hidden) {
        this.hiddenAsFollowedHost = hidden;
        this.setInvisible(hidden);
        this.setCustomNameVisible(!hidden);
    }

    @Override
    public PlayerSkin getSkin() {
        PlayerSkin skin = skinSupplier != null ? skinSupplier.get() : null;
        return skin != null ? skin : DefaultPlayerSkin.get(getUUID());
    }

    @Override
    public boolean isSpectator() {
        return false;
    }

    @Override
    public boolean isCreative() {
        return false;
    }

    @Override
    protected void updatePlayerPose() {
        // Pose is driven explicitly by synced EntitySync packets
    }

    @Override
    public boolean shouldRenderAtSqrDistance(double distanceSqr) {
        if (hiddenAsFollowedHost) {
            return false;
        }
        return super.shouldRenderAtSqrDistance(distanceSqr);
    }

    @Override
    public boolean isInvisibleTo(Player viewer) {
        if (hiddenAsFollowedHost) {
            return true;
        }
        return super.isInvisibleTo(viewer);
    }

    public void applySync(EntitySync sync, boolean hideAsHost, int interpSteps) {
        this.hiddenAsFollowedHost = hideAsHost;

        if (this.distanceToSqr(sync.getX(), sync.getY(), sync.getZ()) > SNAP_DISTANCE_SQR || interpSteps <= 1) {
            this.snapTo(sync.getX(), sync.getY(), sync.getZ(), sync.getYaw(), sync.getPitch());
            this.setYHeadRot(sync.getHeadYaw());
            this.setYBodyRot(sync.getYaw());
        } else {
            this.moveOrInterpolateTo(new Vec3(sync.getX(), sync.getY(), sync.getZ()), sync.getYaw(), sync.getPitch());
            this.setYHeadRot(sync.getHeadYaw());
        }
        this.setDeltaMovement(sync.getVx(), sync.getVy(), sync.getVz());

        int flags = sync.getFlags();
        this.setShiftKeyDown((flags & EntitySync.FLAG_SNEAKING) != 0);
        this.setSprinting((flags & EntitySync.FLAG_SPRINTING) != 0);
        this.setSwimming((flags & EntitySync.FLAG_SWIMMING) != 0);
        this.setGlowingTag((flags & EntitySync.FLAG_GLOWING) != 0);
        this.setInvisible(hideAsHost || (flags & EntitySync.FLAG_INVISIBLE) != 0);
        this.setSharedFlagOnFire((flags & EntitySync.FLAG_ON_FIRE) != 0);
        this.setSharedFlag(7, (flags & EntitySync.FLAG_FALL_FLYING) != 0);

        Pose[] poses = Pose.values();
        int poseOrd = sync.getPoseOrdinal();
        if (poseOrd >= 0 && poseOrd < poses.length) {
            this.setPose(poses[poseOrd]);
        }

        if (!sync.getDisplayName().isBlank()) {
            this.setCustomName(Component.literal(sync.getDisplayName()));
        }
        this.setCustomNameVisible(!hideAsHost);

        if ((flags & EntitySync.FLAG_SWING_MAIN_HAND) != 0) {
            this.swing(InteractionHand.MAIN_HAND);
        } else if ((flags & EntitySync.FLAG_SWING_OFF_HAND) != 0) {
            this.swing(InteractionHand.OFF_HAND);
        }

        applyEquipment(sync);
    }

    private void applyEquipment(EntitySync sync) {
        EnumSet<EquipmentSlot> updatedSlots = EnumSet.noneOf(EquipmentSlot.class);
        EquipmentSlot[] allSlots = EquipmentSlot.values();
        for (EquipmentEntry entry : sync.getEquipment()) {
            int ord = entry.getSlotOrdinal();
            if (ord < 0 || ord >= allSlots.length) {
                continue;
            }
            EquipmentSlot slot = allSlots[ord];
            updatedSlots.add(slot);
            ItemStack stack = createDisplayStack(entry.getItemKey(), entry.getEnchanted());
            this.setItemSlot(slot, stack);
        }
        for (EquipmentSlot slot : allSlots) {
            if (!updatedSlots.contains(slot) && !this.getItemBySlot(slot).isEmpty()) {
                this.setItemSlot(slot, ItemStack.EMPTY);
            }
        }
    }

    private static ItemStack createDisplayStack(String itemKey, boolean enchanted) {
        if (itemKey == null || itemKey.isBlank()) {
            return ItemStack.EMPTY;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemKey);
        if (id == null) {
            return ItemStack.EMPTY;
        }
        Optional<Item> itemOpt = BuiltInRegistries.ITEM.getOptional(id);
        if (itemOpt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = itemOpt.get().getDefaultInstance();
        if (enchanted && !stack.isEmpty()) {
            stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, Boolean.TRUE);
        }
        return stack;
    }
}
