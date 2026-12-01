package com.infinitestats.client;

import net.minecraft.client.Minecraft;
import net.minecraft.core.RegistryAccess;

/**
 * 客户端侧动态注册表访问入口。
 *
 * <p>1.21.1 起物品、配方等流式编解码器都需要 {@code RegistryFriendlyByteBuf}，
 * 所以在客户端发包时必须拿到当前世界的注册表；单独放一个客户端类里，
 * 避免公共网络层在专用服务器上直接引用 {@link Minecraft}。</p>
 */
public final class ClientRegistryAccess {

    private ClientRegistryAccess() {
    }

    public static RegistryAccess get() {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level != null) {
            return minecraft.level.registryAccess();
        }
        if (minecraft.getConnection() != null) {
            return minecraft.getConnection().registryAccess();
        }
        return RegistryAccess.EMPTY;
    }
}
