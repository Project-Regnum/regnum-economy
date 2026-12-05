package dev.regnum.economy.client;

import dev.regnum.economy.money.BalancePayload;
import dev.regnum.economy.money.WalletMenu;
import dev.regnum.economy.money.WalletPackets;
import dev.regnum.economy.trade.TradeMenu;
import dev.regnum.economy.trade.TradePackets;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.gui.screens.MenuScreens;

public class RegnumEconomyClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        NpcClient.register();
        MenuScreens.register(TradeMenu.type(), TradeScreen::new);
        MenuScreens.register(WalletMenu.type(), WalletScreen::new);
        ClientPlayNetworking.registerGlobalReceiver(WalletPackets.State.TYPE, (payload, context) -> {
            if (context.player().containerMenu instanceof WalletMenu menu) {
                if (context.client().screen instanceof WalletScreen screen && screen.getMenu() == menu) screen.accept(payload);
                else menu.setState(payload);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(TradePackets.State.TYPE, (payload, context) -> {
            if (context.player().containerMenu instanceof TradeMenu menu) {
                menu.setState(payload);
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(TradePackets.Partner.TYPE, (payload, context) -> {
            if (context.client().screen instanceof TradeScreen trade) trade.acceptPartner(payload);
        });
        ClientPlayNetworking.registerGlobalReceiver(dev.regnum.economy.market.MarketPackets.Parties.TYPE, (payload, context) -> {
            if (context.client().screen instanceof MarketScreen market) market.acceptParties(payload);
        });
        ClientPlayNetworking.registerGlobalReceiver(dev.regnum.economy.market.MarketPackets.State.TYPE, (state, context) -> {
            var client = context.client();
            if (client.screen instanceof MarketScreen market) market.accept(state);
            else if (state.open() && state.request() == 0
                    && (client.screen == null || client.screen instanceof net.minecraft.client.gui.screens.ChatScreen)) {
                client.setScreen(new MarketScreen(state));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(BalancePayload.TYPE, (payload, context) ->
                BalanceHud.setBalance(payload.amount()));
        ClientPlayConnectionEvents.INIT.register((handler, client) -> BalanceHud.setBalance(-1));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> BalanceHud.setBalance(-1));
        BalanceHud.initialize();
    }
}
