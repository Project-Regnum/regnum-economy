package dev.regnum.economy.trade;

import dev.regnum.economy.TestPlayers;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

public final class TradeRequestTests implements FabricGameTest {
    @GameTest(template = EMPTY_STRUCTURE, batch = "economy_integration")
    public void declineAndCancelRemoveOnlyTheMatchingRequest(GameTestHelper h) {
        var first = TestPlayers.create(h);
        var recipient = TestPlayers.create(h);
        var other = TestPlayers.create(h);
        Trades.remember(first, recipient);
        Trades.remember(other, recipient);
        h.assertTrue(Trades.decline(recipient.createCommandSourceStack(), recipient, null) == 0
                        && Trades.hasRequest(first, recipient) && Trades.hasRequest(other, recipient),
                "With several requests the recipient must name the player");
        h.assertTrue(Trades.decline(recipient.createCommandSourceStack(), recipient, first) == 1
                        && !Trades.hasRequest(first, recipient) && Trades.hasRequest(other, recipient),
                "Declining removes only that sender's request");
        h.assertTrue(Trades.decline(first.createCommandSourceStack(), first, other) == 0 && Trades.hasRequest(other, recipient),
                "Only the recipient can decline a request");
        h.assertTrue(Trades.cancelRequest(first.createCommandSourceStack(), first) == 0, "There is nothing left to cancel");
        h.assertTrue(Trades.cancelRequest(other.createCommandSourceStack(), other) == 1 && !Trades.hasRequest(other, recipient),
                "The sender cancels their own request");
        h.succeed();
    }
}
