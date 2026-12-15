package com.infinitestats.network.packet.crafting;

import com.infinitestats.crafting.PortableCraftingMenu;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

// ========== 随身工作台 / 熔炉 联动 Refined Storage ==========

/** 工作台：JEI 一键转移配方时，按给定 3x3 材料布局从背包/存储网络补充材料。 */
public final class CraftingRecipeFillPacket {
    private final Ingredient[] ingredients = new Ingredient[9];

    public CraftingRecipeFillPacket(Ingredient[] grid) {
        System.arraycopy(grid, 0, ingredients, 0, 9);
    }

    public static void encode(CraftingRecipeFillPacket msg, FriendlyByteBuf buf) {
        for (int i = 0; i < 9; i++) {
            msg.ingredients[i].toNetwork(buf);
        }
    }

    public static CraftingRecipeFillPacket decode(FriendlyByteBuf buf) {
        CraftingRecipeFillPacket msg = new CraftingRecipeFillPacket(new Ingredient[9]);
        for (int i = 0; i < 9; i++) {
            msg.ingredients[i] = Ingredient.fromNetwork(buf);
        }
        return msg;
    }

    public static void handle(CraftingRecipeFillPacket msg, Supplier<NetworkEvent.Context> ctx) {
        ctx.get().enqueueWork(() -> {
            ServerPlayer player = ctx.get().getSender();
            if (player == null) return;
            if (player.containerMenu instanceof PortableCraftingMenu m) {
                m.fillGridFromIngredients(msg.ingredients);
            }
        });
        ctx.get().setPacketHandled(true);
    }
}
