package dev.regnum.economy.money;

import dev.regnum.economy.TestPlayers;
import dev.regnum.economy.market.PendingPenalties;
import java.nio.file.Files;
import net.minecraft.world.level.storage.LevelResource;
import net.fabricmc.fabric.api.gametest.v1.FabricGameTest;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

public final class DeathPenaltyTests implements FabricGameTest {
    static ServerPlayer funded(GameTestHelper h, long balance) {
        var player = TestPlayers.create(h);
        try (var operation = WalletPersistence.begin(player)) {
            CoinBalances.set(player, balance);
            h.assertTrue(operation.commit(), "Test balance commits");
        }
        return player;
    }

    private static void killWithPenalty(ServerPlayer victim, ServerPlayer killer) {
        var server = victim.getServer();
        var source = server.createCommandSourceStack().withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, "gamerule regnumEconomyDeathDropPercent 10");
        try {
            kill(victim, killer);
        } finally {
            server.getCommands().performPrefixedCommand(source, "gamerule regnumEconomyDeathDropPercent 0");
        }
    }

    private static void kill(ServerPlayer victim, ServerPlayer killer) {
        victim.setLastHurtByPlayer(killer);
        victim.setHealth(0);
        victim.die(victim.damageSources().playerAttack(killer));
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "death_penalty")
    public void defaultDeathDoesNotMoveCopper(GameTestHelper h) {
        var victim = funded(h, 1000);
        var killer = funded(h, 5);
        kill(victim, killer);
        h.assertTrue(CoinBalances.get(victim) == 1000 && CoinBalances.get(killer) == 5,
                "A new world defaults to a neutral PvP death penalty");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "death_penalty")
    public void victimCursorItemCannotSkipDeathPenalty(GameTestHelper h) {
        var victim = funded(h, 1000);
        var killer = funded(h, 0);
        victim.containerMenu.setCarried(new ItemStack(Items.DIAMOND));
        killWithPenalty(victim, killer);
        h.assertTrue(CoinBalances.get(victim) == 900 && CoinBalances.get(killer) == 100,
                "A cursor item must not let the victim skip the 10% death transfer (victim="
                        + CoinBalances.get(victim) + ", killer=" + CoinBalances.get(killer) + ")");
        h.assertTrue(victim.containerMenu.getCarried().isEmpty(), "The cursor item leaves the dead player's menu");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "death_penalty")
    public void busyKillerIsPaidExactlyOnceAfterTheVictimIsDebited(GameTestHelper h) {
        var server = h.getLevel().getServer();
        var victim = funded(h, 1005);
        var killer = funded(h, 7);
        killer.containerMenu.setCarried(new ItemStack(Items.STICK));
        killWithPenalty(victim, killer);
        h.assertTrue(CoinBalances.get(victim) == 905 && CoinBalances.get(killer) == 7
                        && PendingPenalties.owedTo(server, killer.getUUID()) == 100,
                "The victim pays 10% (rounded down) at death, and the busy killer is owed it");
        PendingPenalties.settleAll(server);
        h.assertTrue(CoinBalances.get(killer) == 7 && PendingPenalties.owedTo(server, killer.getUUID()) == 100,
                "A killer holding a cursor item is not checkpointed or paid yet");
        killer.containerMenu.setCarried(ItemStack.EMPTY);
        PendingPenalties.settleAll(server);
        PendingPenalties.settleAll(server);
        h.assertTrue(CoinBalances.get(killer) == 107 && CoinBalances.get(victim) == 905
                        && PendingPenalties.owedTo(server, killer.getUUID()) == 0,
                "The pending penalty settles exactly once when the killer becomes free");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "death_penalty")
    public void disconnectedKillerLeavesAPersistedDebt(GameTestHelper h) {
        var server = h.getLevel().getServer();
        var victim = funded(h, 500);
        var killer = funded(h, 0);
        killer.disconnect();
        killWithPenalty(victim, killer);
        h.assertTrue(CoinBalances.get(victim) == 450 && PendingPenalties.owedTo(server, killer.getUUID()) == 50,
                "A disconnected killer cannot escape payment and the victim cannot spend the penalty");
        h.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE, batch = "death_penalty")
    public void journalWriteFailureAtDeathMovesNoCopper(GameTestHelper h) throws Exception {
        var server = h.getLevel().getServer();
        var victim = funded(h, 1000);
        var killer = funded(h, 0);
        var busyVictim = funded(h, 1000);
        var busyKiller = funded(h, 0);
        busyKiller.containerMenu.setCarried(new ItemStack(Items.STICK));
        var root = server.getWorldPath(LevelResource.ROOT);
        var directory = root.resolve("data");
        var backup = root.resolve("data-death-failure-fixture");
        Files.move(directory, backup);
        try {
            Files.createFile(directory);
            killWithPenalty(victim, killer);
            killWithPenalty(busyVictim, busyKiller);
        } finally {
            Files.deleteIfExists(directory);
            Files.move(backup, directory);
        }
        h.assertTrue(CoinBalances.get(victim) == 1000 && CoinBalances.get(killer) == 0
                        && CoinBalances.get(busyVictim) == 1000 && PendingPenalties.owedTo(server, busyKiller.getUUID()) == 0
                        && WalletPersistence.available(server),
                "A failed save at death neither duplicates nor destroys copper");
        h.succeed();
    }
}
