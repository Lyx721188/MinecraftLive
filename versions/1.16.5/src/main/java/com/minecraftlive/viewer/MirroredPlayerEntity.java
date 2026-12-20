package com.minecraftlive.viewer;

import com.minecraftlive.protocol.EntitySync;
import com.minecraftlive.protocol.EquipmentEntry;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.minecraft.MinecraftProfileTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.util.EnumSet;
import java.util.Optional;

public final class MirroredPlayerEntity extends RemotePlayer {
    private static final double SNAP_DISTANCE_SQR = 32.0D * 32.0D;

    private volatile ResourceLocation customSkinLocation;
    private volatile String customModelName = "default";
    private boolean hiddenAsFollowedHost = false;
    private boolean hasAppliedSkinTexture = false;

    public MirroredPlayerEntity(ClientLevel level, GameProfile profile, boolean hasSkinTexture) {
        super(level, profile);
        this.hasAppliedSkinTexture = hasSkinTexture;
        loadSkin(profile);
        this.setNoGravity(true);
        this.setInvulnerable(true);
        this.setSilent(true);
        this.noPhysics = true;
    }

    public boolean hasAppliedSkinTexture() {
        return hasAppliedSkinTexture;
    }

    public void updateProfileSkin(GameProfile profile, boolean hasSkinTexture) {
        this.hasAppliedSkinTexture = hasSkinTexture;
        loadSkin(profile);
    }

    private void loadSkin(GameProfile profile) {
        if (!hasAppliedSkinTexture && profile.getProperties().isEmpty()) {
            return;
        }
        Minecraft.getInstance().getSkinManager().registerSkins(profile, new net.minecraft.client.resources.SkinManager.SkinTextureCallback() {
            @Override
            public void onSkinTextureAvailable(MinecraftProfileTexture.Type type, ResourceLocation location, MinecraftProfileTexture texture) {
                if (type == MinecraftProfileTexture.Type.SKIN) {
                    customSkinLocation = location;
                    String model = texture.getMetadata("model");
                    customModelName = model == null ? "default" : model;
                }
            }
        }, false);
    }

    public void setHiddenAsFollowedHost(boolean hidden) {
        this.hiddenAsFollowedHost = hidden;
        this.setInvisible(hidden);
        this.setCustomNameVisible(!hidden);
    }

    @Override
    public boolean isSkinLoaded() {
        return customSkinLocation != null || super.isSkinLoaded();
    }

    @Override
    public ResourceLocation getSkinTextureLocation() {
        return customSkinLocation != null ? customSkinLocation : DefaultPlayerSkin.getDefaultSkin(getUUID());
    }

    @Override
    public String getModelName() {
        return customSkinLocation != null ? customModelName : DefaultPlayerSkin.getSkinModelName(getUUID());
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
            this.moveTo(sync.getX(), sync.getY(), sync.getZ(), sync.getYaw(), sync.getPitch());
            this.setYHeadRot(sync.getHeadYaw());
            this.setYBodyRot(sync.getYaw());
        } else {
            this.lerpTo(sync.getX(), sync.getY(), sync.getZ(), sync.getYaw(), sync.getPitch(), interpSteps, false);
            this.lerpHeadTo(sync.getHeadYaw(), interpSteps);
        }
        this.setDeltaMovement(sync.getVx(), sync.getVy(), sync.getVz());

        int flags = sync.getFlags();
        this.setShiftKeyDown((flags & EntitySync.FLAG_SNEAKING) != 0);
        this.setSprinting((flags & EntitySync.FLAG_SPRINTING) != 0);
        this.setSwimming((flags & EntitySync.FLAG_SWIMMING) != 0);
        this.setGlowing((flags & EntitySync.FLAG_GLOWING) != 0);
        this.setInvisible(hideAsHost || (flags & EntitySync.FLAG_INVISIBLE) != 0);
        this.setSharedFlag(0, (flags & EntitySync.FLAG_ON_FIRE) != 0);
        this.setSharedFlag(7, (flags & EntitySync.FLAG_FALL_FLYING) != 0);

        Pose[] poses = Pose.values();
        int poseOrd = sync.getPoseOrdinal();
        if (poseOrd >= 0 && poseOrd < poses.length) {
            this.setPose(poses[poseOrd]);
        }

        if (sync.getDisplayName() != null && !sync.getDisplayName().trim().isEmpty()) {
            this.setCustomName(new TextComponent(sync.getDisplayName()));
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
        if (itemKey == null || itemKey.trim().isEmpty()) {
            return ItemStack.EMPTY;
        }
        ResourceLocation id = ResourceLocation.tryParse(itemKey);
        if (id == null) {
            return ItemStack.EMPTY;
        }
        Optional<Item> itemOpt = Registry.ITEM.getOptional(id);
        if (!itemOpt.isPresent()) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = itemOpt.get().getDefaultInstance();
        if (enchanted && !stack.isEmpty()) {
            CompoundTag ench = new CompoundTag();
            ench.putString("id", "minecraft:unbreaking");
            ench.putShort("lvl", (short) 1);
            ListTag list = new ListTag();
            list.add(ench);
            stack.getOrCreateTag().put("Enchantments", list);
        }
        return stack;
    }
}
