package net.pryzma.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import java.util.function.Predicate;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.PermissionCheck;
import net.minecraft.server.permissions.PermissionProviderCheck;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.level.ChunkPos;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.pryzma.world.PrPregenTask;

/**
 * Command dispatcher for {@code /pryzma}.
 */
public final class PrCommands {
    private static final SuggestionProvider<CommandSourceStack> MODE_SUGGESTIONS = SuggestionProviders.serverOnly((server, ctx, builder) -> {
        builder.suggest("full");
        builder.suggest("lod");
        return builder.buildFuture();
    });

    private PrCommands() {
    }

    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        register(dispatcher, new PermissionProviderCheck<>(new PermissionCheck.Require(Permissions.COMMANDS_GAMEMASTER)));
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher, Predicate<CommandSourceStack> requirement) {
        LiteralArgumentBuilder<CommandSourceStack> root = literal("pryzma")
                .requires(requirement);

        // Subcommand: pregen
        root.then(literal("pregen")
                // /pryzma pregen <radius> [mode]
                .then(argument("radius", IntegerArgument.integer(1, 256))
                        .then(argument("mode", StringArgument.word())
                                .suggests(MODE_SUGGESTIONS)
                                .executes(ctx -> startPregen(ctx.getSource(), IntegerArgument.getInteger(ctx, "radius"),
                                        StringArgument.getString(ctx, "mode"))))
                        .executes(ctx -> startPregen(ctx.getSource(), IntegerArgument.getInteger(ctx, "radius"), "full")))
                // /pryzma pregen start <radius> [mode]
                .then(literal("start")
                        .then(argument("radius", IntegerArgument.integer(1, 256))
                                .then(argument("mode", StringArgument.word())
                                        .suggests(MODE_SUGGESTIONS)
                                        .executes(ctx -> startPregen(ctx.getSource(), IntegerArgument.getInteger(ctx, "radius"),
                                                StringArgument.getString(ctx, "mode"))))
                                .executes(ctx -> startPregen(ctx.getSource(), IntegerArgument.getInteger(ctx, "radius"), "full"))))
                // /pryzma pregen stop
                .then(literal("stop")
                        .executes(ctx -> stopPregen(ctx.getSource())))
                // /pryzma pregen cancel
                .then(literal("cancel")
                        .executes(ctx -> stopPregen(ctx.getSource())))
                // /pryzma pregen status
                .then(literal("status")
                        .executes(ctx -> statusPregen(ctx.getSource())))
                // /pryzma pregen without arguments -> status
                .executes(ctx -> statusPregen(ctx.getSource()))
        );

        // Subcommand: help
        root.then(literal("help")
                .executes(ctx -> sendHelp(ctx.getSource())));

        // Fallback root executes: help
        root.executes(ctx -> sendHelp(ctx.getSource()));

        dispatcher.register(root);
    }

    // Celian: Why not just call Commands.literal?
    // Ranni: Commands.<clinit> pulls Permission -> BuiltInRegistries -> Bootstrap and breaks headless JUnit runs. Delegating straight to Brigadier produces the exact same node.
    private static LiteralArgumentBuilder<CommandSourceStack> literal(String name) {
        return LiteralArgumentBuilder.literal(name);
    }

    private static <T> RequiredArgumentBuilder<CommandSourceStack, T> argument(String name, ArgumentType<T> type) {
        return RequiredArgumentBuilder.argument(name, type);
    }

    private static int startPregen(CommandSourceStack source, int radius, String modeStr) {
        ServerLevel level = source.getLevel();
        BlockPos pos = BlockPos.containing(source.getPosition());
        ChunkPos origin = ChunkPos.containing(pos);
        PrPregenTask.Mode mode = "lod".equalsIgnoreCase(modeStr) || "surface".equalsIgnoreCase(modeStr)
                ? PrPregenTask.Mode.LOD
                : PrPregenTask.Mode.FULL;
        PrPregenTask.start(source, level, origin.x(), origin.z(), radius, mode);
        return Command.SINGLE_SUCCESS;
    }

    private static int stopPregen(CommandSourceStack source) {
        PrPregenTask.stop(source);
        return Command.SINGLE_SUCCESS;
    }

    private static int statusPregen(CommandSourceStack source) {
        PrPregenTask.status(source);
        return Command.SINGLE_SUCCESS;
    }

    private static int sendHelp(CommandSourceStack source) {
        source.sendSuccess(() -> Component.empty()
                .append(Component.translatable("pryzma.command.help.header"))
                .append("\n")
                .append(Component.translatable("pryzma.command.help.pregen"))
                .append("\n")
                .append(Component.translatable("pryzma.command.help.stop"))
                .append("\n")
                .append(Component.translatable("pryzma.command.help.status")), false);
        return Command.SINGLE_SUCCESS;
    }
}
