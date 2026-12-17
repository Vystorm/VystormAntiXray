package at.esoren.vystormantixray.command;

import static at.esoren.vystormantixray.FullMode.ADMIN;
import static at.esoren.vystormantixray.FullMode.SEE;

import Vystorm.vystorm_core.commands.Arg;
import Vystorm.vystorm_core.commands.CommandSpec;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/**
 * The {@code /antixray} command tree (Core's command service: help, aliases and tab completion come from Core). Each
 * leaf routes to {@link AdminCommands}; static so the command test routes it to a mock. Server thread only.
 * Internal, not API.
 */
public final class AntiXrayCommand {
    private AntiXrayCommand() { }

    private static Arg<String> stateArgument() {
        return Arg.word("state").suggests(List.of("on", "off"));
    }

    private static Arg<String> confirmation() {
        return Arg.choice("confirm", "confirm").optional();
    }

    /** The /antixray tree; static so the command test routes it to a mock of the commands. */
    public static CommandSpec spec(AdminCommands x) {
        // the root has no permission of its own, so players with only vystormantixray.see reach /antixray see
        return CommandSpec.command("antixray").aliases("vantixray")
                .visibleWhen((CommandSender c) -> c.hasPermission(ADMIN) || c.hasPermission(SEE))
                .executes(ctx -> x.root(ctx.sender()))
                .sub("prepare", s -> s.permission(ADMIN).arg(Arg.integer("radius", 0, 1_000_000)).executes(ctx -> x.prepare(ctx.sender(), ctx.get("radius"))))
                .sub("status", s -> s.permission(ADMIN).executes(ctx -> x.status(ctx.sender())))
                .sub("on", s -> s.permission(ADMIN).executes(ctx -> x.switchOn(ctx.sender())))
                .sub("off", s -> s.permission(ADMIN).executes(ctx -> x.switchOff(ctx.sender())))
                .sub("see", s -> s.visibleWhen(c -> c.hasPermission(SEE) || c.hasPermission(ADMIN))
                        .arg(Arg.word("player").suggests((ctx, prefix) -> x.seeSuggestions(ctx.sender())).optional())
                        .arg(Arg.word("state").suggests(List.of("on", "off", "renew")).optional())
                        .executes(ctx -> x.see(ctx.sender(), ctx.input("player"), ctx.input("state"))))
                .sub("reveal-all", s -> s.permission(ADMIN).arg(Arg.playerName("player")).arg(confirmation()).executes(ctx -> {
                    String name = ctx.get("player");
                    if (!(ctx.sender() instanceof Player) || ctx.input("confirm") != null) x.revealAll(ctx.sender(), name);
                    else x.revealWarning(ctx.sender(), name);
                }))
                .sub("reset", s -> s.permission(ADMIN).arg(Arg.playerName("player")).executes(ctx -> x.reset(ctx.sender(), ctx.get("player"))))
                .sub("forget", s -> s.permission(ADMIN).arg(Arg.word("player").suggests((ctx, prefix) -> x.forgetSuggestions(prefix))).arg(confirmation()).executes(ctx -> {
                    String name = ctx.get("player");
                    if (ctx.sender() instanceof Player && name.equalsIgnoreCase("all") && ctx.input("confirm") == null) x.bulkWarning(ctx.sender());
                    else x.forget(ctx.sender(), name);
                }))
                .sub("world", s -> s.permission(ADMIN)
                        .arg(Arg.word("world").suggests((ctx, prefix) -> Bukkit.getWorlds().stream().map(World::getName).toList()))
                        .arg(stateArgument()).arg(confirmation())
                        .executes(ctx -> x.world(ctx.sender(), ctx.get("world"), ctx.get("state"), ctx.input("confirm") != null)))
                .sub("menu", s -> s.visibleWhen(c -> c.hasPermission(ADMIN) || c.hasPermission(SEE)).playerOnly().executes(ctx -> x.openMenu(ctx.player())))
                .sub("stats", s -> s.permission(ADMIN).executes(ctx -> x.statsReport(ctx.sender())))
                .build();
    }
}
