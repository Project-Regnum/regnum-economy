package dev.regnum.economy.client;

import dev.regnum.economy.money.WalletPackets;
import dev.sakhno.regnum.ui.client.RoyalGraphics.Icon;
import dev.sakhno.regnum.ui.client.UiFormats;
import dev.sakhno.regnum.ui.client.hud.HudNotices;
import dev.sakhno.regnum.ui.client.hud.InventoryModules;
import net.fabricmc.fabric.api.client.message.v1.ClientReceiveMessageEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;

final class BalanceHud {
    private static long balance = -1;

    private BalanceHud() { }

    static void initialize() {
        InventoryModules.register(1, Component.translatable("screen.regnum-economy.wallet.open"), Icon.COINS,
                () -> balance >= 0 && ClientPlayNetworking.canSend(WalletPackets.Open.TYPE), true,
                (client, parent) -> ClientPlayNetworking.send(new WalletPackets.Open()));
        ClientReceiveMessageEvents.GAME.register((message, overlay) -> {
            if (!overlay && message.getContents() instanceof TranslatableContents contents
                    && contents.getKey().equals("message.regnum-economy.trade.request_received")
                    && contents.getArgs().length >= 1) {
                HudNotices.show("trade_invitation", Icon.TREATY, Component.translatable("hud.regnum-economy.trade"),
                        Component.translatable("hud.regnum-economy.trade_invitation", contents.getArgs()[0]), true);
            }
        });
    }

    static void setBalance(long amount) {
        long previous = balance;
        balance = amount;
        if (previous < 0 || amount < 0 || previous == amount || !HudNotices.canShow()) return;
        long change = amount - previous;
        var delta = Component.literal(change > 0 ? "+" : "−").append(UiFormats.number(Math.abs(change)));
        HudNotices.show("balance", Icon.COINS, Component.translatable("hud.regnum-economy.wallet"),
                Component.translatable("hud.regnum-economy.balance_change", delta, UiFormats.number(amount)), false);
    }
}
