package org.wilkretawesomesauce.alchemancy_essentials.command;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.cibernet.alchemancy.commands.AlchemancyResourceArgument;
import net.cibernet.alchemancy.item.components.InfusedPropertiesHelper;
import net.cibernet.alchemancy.properties.Property;
import net.cibernet.alchemancy.registries.AlchemancyProperties;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceArgument;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemInput;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public final class EssentialsCommands {
    // Datapack folder name generated content is written into, under this world's datapacks directory.
    // Changeable at runtime via "generate location <name>"; defaults to the value below.
    private static String packName = "alchemancy_essentials_generated";
    private static final int PACK_FORMAT = 48;

    private static final String INTERACTION_NAMESPACE = "alchemancy_essentials";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    // Number of chainable "where not <property>" clauses supported. Brigadier collapses repeated
    // argument names to the last match in a single context, so each link in the chain needs its own
    // uniquely-named argument rather than a true self-referencing node.
    private static final int MAX_EXCLUSIONS = 6;
    // Number of chainable "and <property>" links supported in "interaction ... <p> and <p> ... becomes <r>".
    private static final int MAX_INTERACTION_PROPERTIES = 6;
    // Number of chainable "and <filter>" links supported in "where <filter> and <filter> ...".
    private static final int MAX_FILTERS = 6;
    // Number of chainable "and <property>" links supported in "forge_item <p> and <p> ... becomes <r>".
    private static final int MAX_FORGE_ITEM_PROPERTIES = 6;
    // Number of chainable "and <property>" links supported in "warped ... becomes <r> and <r> ...".
    private static final int MAX_WARP_RESULTS = 6;

    private EssentialsCommands() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext context) {
        dispatcher.register(Commands.literal("alchessentials")
                        .requires(source -> source.hasPermission(2))
                        .then(Commands.literal("infuse")
                                .then(Commands.literal("inventory")
                                        .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::infuseInventory))
                                        .then(Commands.literal("remove")
                                                .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::removeInfusionInventory))
                                                .then(Commands.literal("all")
                                                        .executes(EssentialsCommands::removeInfusionInventoryAll))
                                                .then(Commands.literal("slot")
                                                        .then(Commands.argument("slot", IntegerArgumentType.integer(1, 9))
                                                                .executes(EssentialsCommands::removeInfusionInventorySlot)
                                                                .then(Commands.argument("property", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                                                                        .executes(EssentialsCommands::removeInfusionInventorySlotProperty))))))
                                .then(Commands.literal("slot")
                                        .then(Commands.argument("slot", IntegerArgumentType.integer(1, 9))
                                                .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::infuseSlot))))
                                .then(Commands.literal("hotbar")
                                        .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::infuseHotbar)))
                                .then(Commands.literal("all")
                                        .then(buildPropertyWithFilterArgument(context, EssentialsCommands::infuseAll)))
                                .then(Commands.literal("remove")
                                        .then(buildPropertyWithFilterArgument(context, EssentialsCommands::infuseRemoveByFilter))))
                        .then(Commands.literal("dormant")
                                .then(Commands.literal("inventory")
                                        .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::dormantInventory)))
                                .then(Commands.literal("slot")
                                        .then(Commands.argument("slot", IntegerArgumentType.integer(1, 9))
                                                .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::dormantSlot))))
                                .then(Commands.literal("hotbar")
                                        .then(buildPropertyWithExclusionsArgument(context, EssentialsCommands::dormantHotbar)))
                                // Reuses infuseAll's own handler - despite living under "infuse", it never
                                // touches a live ItemStack at all: it walks the whole item registry and
                                // writes straight into the property's dormant tag for every matching ID,
                                // which is exactly "dormant all" already. Filing it here too, under the name
                                // that actually describes what it does, rather than moving/renaming the
                                // original and risking breaking anything already relying on "infuse all".
                                .then(Commands.literal("all")
                                        .then(buildPropertyWithFilterArgument(context, EssentialsCommands::infuseAll))))
                        .then(Commands.literal("generate")
                                .then(Commands.literal("slot")
                                        .then(Commands.argument("slot", IntegerArgumentType.integer(1, 9))
                                                .executes(EssentialsCommands::generate)))
                                .then(Commands.literal("inventory")
                                        .executes(EssentialsCommands::generateInventory))
                                .then(Commands.literal("changes")
                                        .executes(EssentialsCommands::generateChanges)
                                        .then(Commands.literal("auto")
                                                .then(Commands.literal("on").executes(ctx -> setAutoGenerateChanges(ctx, true)))
                                                .then(Commands.literal("off").executes(ctx -> setAutoGenerateChanges(ctx, false)))))
                                .then(Commands.literal("location")
                                        .then(Commands.argument("name", StringArgumentType.string())
                                                .executes(EssentialsCommands::setGenerateLocation))))
                        .then(Commands.literal("undo").executes(EssentialsCommands::undo))
                        .then(Commands.literal("redo").executes(EssentialsCommands::redo))
                        .then(Commands.literal("interaction")
                                .then(Commands.literal("add")
                                        .then(buildInteractionPropertiesArgument(context, EssentialsCommands::interactionAdd)))
                                .then(Commands.literal("remove")
                                        .then(buildInteractionPropertiesArgument(context, EssentialsCommands::interactionRemove))))
                        .then(Commands.literal("warped")
                                .then(Commands.literal("add")
                                        .then(buildWarpedPropertyArgument(context, EssentialsCommands::warpedAdd)))
                                .then(Commands.literal("remove")
                                        .then(buildWarpedPropertyArgument(context, EssentialsCommands::warpedRemove))))
                        .then(Commands.literal("transmutation")
                                .then(Commands.argument("catalyst", ItemArgument.item(context))
                                        .then(Commands.literal("becomes")
                                                .then(Commands.argument("result", ItemArgument.item(context))
                                                        .executes(EssentialsCommands::transmutationAdd)
                                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                                                .executes(EssentialsCommands::transmutationAdd))))))
                        .then(buildForgeItemCommand(context, EssentialsCommands::forgeItemAdd)));
    }

    private static ArgumentBuilder<CommandSourceStack, ?> buildPropertyWithExclusionsArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        RequiredArgumentBuilder<CommandSourceStack, ?> propertyArg =
                Commands.argument("property", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .executes(executor);

        ArgumentBuilder<CommandSourceStack, ?> exclusionChain = buildExclusionChainArgument(context, executor);
        FilterChain filterChain = buildFilterChainArgument(executor);

        LiteralArgumentBuilder<CommandSourceStack> whereClause = Commands.literal("where")
                .then(Commands.literal("not")
                        .then(exclusionChain)
                        .then(filterChain.negated()))
                .then(filterChain.plain());

        return propertyArg.then(whereClause);
    }

    // Builds "<excluded0> [and not <excluded1> [and not <excluded2> ...]]" up to MAX_EXCLUSIONS, mirroring
    // buildTriggerArgument's backward construction with unique argument names per link (Brigadier collapses
    // repeated argument names within one context, so a true self-referencing node can't collect more than
    // one value). Unlike triggers, a single exclusion is enough to execute on its own.
    private static ArgumentBuilder<CommandSourceStack, ?> buildExclusionChainArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        ArgumentBuilder<CommandSourceStack, ?> andNotClause = null;
        for (int i = MAX_EXCLUSIONS - 1; i >= 1; i--) {
            RequiredArgumentBuilder<CommandSourceStack, ?> excludedArg =
                    Commands.argument("excluded" + i, AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                            .executes(executor);
            if (andNotClause != null)
                excludedArg.then(andNotClause);

            andNotClause = Commands.literal("and").then(Commands.literal("not").then(excludedArg));
        }

        RequiredArgumentBuilder<CommandSourceStack, ?> excluded0 =
                Commands.argument("excluded0", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .executes(executor);
        if (andNotClause != null)
            excluded0.then(andNotClause);

        return excluded0;
    }

    // Builds "<property> [where [not] <#tag or "substring"> [and/or/xor [not] <#tag or "substring"> ...]]"
    // for the registry-wide infuse all/remove commands, which have no player inventory to scope down to
    // and so skip the "where not <property>" exclusion chain.
    private static ArgumentBuilder<CommandSourceStack, ?> buildPropertyWithFilterArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        FilterChain filterChain = buildFilterChainArgument(executor);
        return Commands.argument("property", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                .executes(executor)
                .then(Commands.literal("where")
                        .then(filterChain.plain())
                        .then(Commands.literal("not").then(filterChain.negated())));
    }

    // A pair of alternative entry points into the same "<filter0> [op [not] <filter1> ...]" tree: "plain"
    // for "where <filter> ..." and "negated" for "where not <filter> ..." (attached under a "not" literal
    // by the caller, which may already have other children under "not", e.g. property exclusions).
    private record FilterChain(ArgumentBuilder<CommandSourceStack, ?> plain, ArgumentBuilder<CommandSourceStack, ?> negated) {
    }

    private enum FilterOp {
        AND, OR, XOR
    }

    // Builds "<filter0|not filter0> [and/or/xor [not] <filter1> [and/or/xor [not] <filter2> ...]]". Every
    // level offers the same three connectives, each optionally negating the filter that follows it, so the
    // resulting chain reads left to right with no operator precedence, e.g. "A and not B or C" evaluates as
    // ((A and (not B)) or C).
    private static FilterChain buildFilterChainArgument(Command<CommandSourceStack> executor) {
        List<LiteralArgumentBuilder<CommandSourceStack>> continuations = null;

        for (int i = MAX_FILTERS - 1; i >= 1; i--) {
            List<LiteralArgumentBuilder<CommandSourceStack>> levelConnectives = new ArrayList<>();
            for (FilterOp op : FilterOp.values()) {
                String opName = op.name().toLowerCase(Locale.ROOT);
                RequiredArgumentBuilder<CommandSourceStack, ?> plainArg =
                        Commands.argument("filter" + i + "_" + opName, StringArgumentType.string()).executes(executor);
                RequiredArgumentBuilder<CommandSourceStack, ?> notArg =
                        Commands.argument("filter" + i + "_" + opName + "_not", StringArgumentType.string()).executes(executor);

                if (continuations != null) {
                    for (LiteralArgumentBuilder<CommandSourceStack> next : continuations) {
                        plainArg.then(next);
                        notArg.then(next);
                    }
                }

                levelConnectives.add(Commands.literal(opName)
                        .then(plainArg)
                        .then(Commands.literal("not").then(notArg)));
            }
            continuations = levelConnectives;
        }

        RequiredArgumentBuilder<CommandSourceStack, ?> filter0Plain =
                Commands.argument("filter0", StringArgumentType.string()).executes(executor);
        RequiredArgumentBuilder<CommandSourceStack, ?> filter0Not =
                Commands.argument("filter0_not", StringArgumentType.string()).executes(executor);

        if (continuations != null) {
            for (LiteralArgumentBuilder<CommandSourceStack> next : continuations) {
                filter0Plain.then(next);
                filter0Not.then(next);
            }
        }

        return new FilterChain(filter0Plain, filter0Not);
    }

    private record FilterLink(FilterOp op, boolean negated, String raw) {
    }

    private static FilterLink readFilterLink(CommandContext<CommandSourceStack> ctx, int index) {
        for (FilterOp op : FilterOp.values()) {
            String opName = op.name().toLowerCase(Locale.ROOT);
            String plain = tryGetString(ctx, "filter" + index + "_" + opName);
            if (plain != null)
                return new FilterLink(op, false, plain);

            String negated = tryGetString(ctx, "filter" + index + "_" + opName + "_not");
            if (negated != null)
                return new FilterLink(op, true, negated);
        }
        return null;
    }

    private static String tryGetString(CommandContext<CommandSourceStack> ctx, String name) {
        try {
            return StringArgumentType.getString(ctx, name);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // Parses the optional "where [not] <filter> [and/or/xor [not] <filter> ...]" chain into a single
    // predicate over item IDs: each "#namespace:path" filter matches an item tag, anything else does a
    // case-insensitive substring match against the item's ID. Defaults to matching everything when no
    // filter argument was provided at all.
    private static Predicate<ResourceLocation> readFilterPredicate(CommandContext<CommandSourceStack> ctx) {
        String raw = tryGetString(ctx, "filter0");
        boolean negated = false;
        if (raw == null) {
            raw = tryGetString(ctx, "filter0_not");
            negated = true;
        }
        if (raw == null)
            return itemId -> true;

        Predicate<ResourceLocation> result = parseSingleFilter(ctx.getSource(), raw);
        if (negated)
            result = result.negate();

        for (int i = 1; i < MAX_FILTERS; i++) {
            FilterLink link = readFilterLink(ctx, i);
            if (link == null)
                break;

            Predicate<ResourceLocation> parsed = parseSingleFilter(ctx.getSource(), link.raw());
            Predicate<ResourceLocation> next = link.negated() ? parsed.negate() : parsed;

            Predicate<ResourceLocation> previous = result;
            result = switch (link.op()) {
                case AND -> previous.and(next);
                case OR -> previous.or(next);
                case XOR -> itemId -> previous.test(itemId) ^ next.test(itemId);
            };
        }

        return result;
    }

    private static Predicate<ResourceLocation> parseSingleFilter(CommandSourceStack source, String raw) {
        if (raw.startsWith("#")) {
            ResourceLocation tagId;
            try {
                tagId = ResourceLocation.parse(raw.substring(1));
            } catch (RuntimeException e) {
                source.sendFailure(Component.literal("Invalid item tag: " + raw));
                return itemId -> false;
            }

            TagKey<Item> tagKey = TagKey.create(Registries.ITEM, tagId);
            return itemId -> BuiltInRegistries.ITEM.getHolder(itemId).map(holder -> holder.is(tagKey)).orElse(false);
        }

        String needle = raw.toLowerCase(Locale.ROOT);
        return itemId -> itemId.toString().toLowerCase(Locale.ROOT).contains(needle);
    }

    // Builds "<prop0> [and <prop1> ...] becomes <result|null>" up to MAX_INTERACTION_PROPERTIES properties.
    // A single property is enough before "becomes" - nothing about a forged_property recipe's "properties"
    // list requires 2+ entries. "becomes null" writes an empty "result" array, matching cancel-style
    // recipes like buoyant_dense_cancel.json.
    private static ArgumentBuilder<CommandSourceStack, ?> buildInteractionPropertiesArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        ArgumentBuilder<CommandSourceStack, ?> becomesClause = Commands.literal("becomes")
                .then(Commands.argument("result", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .executes(executor))
                .then(Commands.literal("null").executes(executor));

        ArgumentBuilder<CommandSourceStack, ?> andClause = null;
        for (int i = MAX_INTERACTION_PROPERTIES - 1; i >= 1; i--) {
            RequiredArgumentBuilder<CommandSourceStack, ?> propArg =
                    Commands.argument("prop" + i, AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                            .then(becomesClause);
            if (andClause != null)
                propArg.then(andClause);

            andClause = Commands.literal("and").then(propArg);
        }

        RequiredArgumentBuilder<CommandSourceStack, ?> prop0 =
                Commands.argument("prop0", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .then(becomesClause);
        if (andClause != null)
            prop0.then(andClause);

        return prop0;
    }

    // Builds "<trigger> becomes <result0> [and <result1> ...]" (or "becomes null") for "warped". Unlike
    // "interaction", the real alchemancy:property_warp recipe schema takes exactly one triggering property
    // but allows multiple result properties - the opposite cardinality of forged_property, which allows
    // multiple properties but only one result (confirmed against the shipped recipes under
    // data/alchemancy/recipe/property/warped/, e.g. spiking.json: properties=[spiking],
    // result=[bouncy, slippery]).
    private static ArgumentBuilder<CommandSourceStack, ?> buildWarpedPropertyArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        ArgumentBuilder<CommandSourceStack, ?> becomesClause = Commands.literal("becomes")
                .then(buildWarpResultChainArgument(context, executor))
                .then(Commands.literal("null").executes(executor));

        return Commands.argument("trigger", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                .then(becomesClause);
    }

    // Builds "<wresult0> [and <wresult1> ...]" up to MAX_WARP_RESULTS, mirroring the exclusion/property
    // chain pattern elsewhere in this file: Brigadier collapses repeated argument names within one context,
    // so each link needs its own uniquely named argument rather than a true self-referencing node.
    private static ArgumentBuilder<CommandSourceStack, ?> buildWarpResultChainArgument(CommandBuildContext context, Command<CommandSourceStack> executor) {
        ArgumentBuilder<CommandSourceStack, ?> andClause = null;
        for (int i = MAX_WARP_RESULTS - 1; i >= 1; i--) {
            RequiredArgumentBuilder<CommandSourceStack, ?> resultArg =
                    Commands.argument("wresult" + i, AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                            .executes(executor);
            if (andClause != null)
                resultArg.then(andClause);

            andClause = Commands.literal("and").then(resultArg);
        }

        RequiredArgumentBuilder<CommandSourceStack, ?> wresult0 =
                Commands.argument("wresult0", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .executes(executor);
        if (andClause != null)
            wresult0.then(andClause);

        return wresult0;
    }

    private static List<ResourceLocation> readWarpResults(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        List<ResourceLocation> results = new ArrayList<>();
        for (int i = 0; i < MAX_WARP_RESULTS; i++) {
            try {
                Holder<Property> result = ResourceArgument.getResource(ctx, "wresult" + i, AlchemancyProperties.REGISTRY_KEY);
                results.add(result.unwrapKey().orElseThrow().location());
            } catch (IllegalArgumentException e) {
                break;
            }
        }
        return results;
    }

    // Builds the whole "forge_item" node: "[<prop0> [and <prop1> ...]] [<catalyst>] becomes <result>
    // [<count>]" up to MAX_FORGE_ITEM_PROPERTIES properties, matching the real alchemancy:forged_item
    // schema (properties, optional catalyst item, item result with count) confirmed against files like
    // data/alchemancy/recipe/forged_items/torch.json. Properties and catalyst are each individually
    // optional, but at least one of the two is required to start the command off, so the literal offers two
    // entry points: straight into a catalyst item, or into the property chain (which itself may still be
    // followed by a catalyst before "becomes").
    private static LiteralArgumentBuilder<CommandSourceStack> buildForgeItemCommand(CommandBuildContext context, Command<CommandSourceStack> executor) {
        ArgumentBuilder<CommandSourceStack, ?> becomesClause = Commands.literal("becomes")
                .then(Commands.argument("result", ItemArgument.item(context))
                        .executes(executor)
                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 64))
                                .executes(executor)));

        RequiredArgumentBuilder<CommandSourceStack, ?> catalystOnly =
                Commands.argument("catalyst", ItemArgument.item(context)).then(becomesClause);

        ArgumentBuilder<CommandSourceStack, ?> catalystThenBecomes =
                Commands.argument("catalyst", ItemArgument.item(context)).then(becomesClause);

        ArgumentBuilder<CommandSourceStack, ?> andClause = null;
        for (int i = MAX_FORGE_ITEM_PROPERTIES - 1; i >= 1; i--) {
            RequiredArgumentBuilder<CommandSourceStack, ?> propArg =
                    Commands.argument("prop" + i, AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                            .then(becomesClause)
                            .then(catalystThenBecomes);
            if (andClause != null)
                propArg.then(andClause);

            andClause = Commands.literal("and").then(propArg);
        }

        RequiredArgumentBuilder<CommandSourceStack, ?> prop0 =
                Commands.argument("prop0", AlchemancyResourceArgument.resource(context, AlchemancyProperties.REGISTRY_KEY))
                        .then(becomesClause)
                        .then(catalystThenBecomes);
        if (andClause != null)
            prop0.then(andClause);

        return Commands.literal("forge_item")
                .then(catalystOnly)
                .then(prop0);
    }

    // A single ItemStack slot mutation, capturing enough to undo (restore "before") or redo (reapply
    // "after") it later. "list" is the live NonNullList reference from the player's Inventory, so undo/redo
    // still works as long as the slot itself hasn't been repurposed for something else since.
    private record StackEdit(NonNullList<ItemStack> list, int index, ItemStack before, ItemStack after) {
    }

    // A single item's addition to (or removal from) a property's dormant-property tag file.
    private record TagEdit(Path datapackRoot, ResourceLocation propertyId, ResourceLocation itemId) {
    }

    // Whether every recorded change (and every undo/redo) automatically rewrites changes.json, instead of
    // only doing so when "generate changes" is run manually. On by default.
    private static boolean autoGenerateChanges = true;

    private static void recordStackEdits(CommandSourceStack source, List<StackEdit> edits, String description) {
        if (edits.isEmpty())
            return;

        pushChange(source, new ChangeHistory.Change(description,
                () -> edits.forEach(edit -> edit.list().set(edit.index(), edit.before())),
                () -> edits.forEach(edit -> edit.list().set(edit.index(), edit.after()))));
    }

    private static void recordTagEdits(CommandSourceStack source, List<TagEdit> edits, String description) {
        if (edits.isEmpty())
            return;

        pushChange(source, new ChangeHistory.Change(description,
                () -> edits.forEach(edit -> removeDormantTag(edit.datapackRoot(), edit.propertyId(), edit.itemId())),
                () -> edits.forEach(edit -> writeDormantTag(edit.datapackRoot(), edit.propertyId(), edit.itemId()))));
    }

    private static void pushChange(CommandSourceStack source, ChangeHistory.Change change) {
        ChangeHistory.push(change);
        autoWriteChangesIfEnabled(source);
    }

    private static void autoWriteChangesIfEnabled(CommandSourceStack source) {
        if (autoGenerateChanges)
            writeChangesFile(source);
    }

    private static int undo(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ChangeHistory.Change change = ChangeHistory.undo();
        if (change == null) {
            source.sendFailure(Component.literal("Nothing to undo."));
            return 0;
        }

        autoWriteChangesIfEnabled(source);
        source.sendSuccess(() -> Component.literal("Undid: " + change.description()), false);
        return 1;
    }

    private static int redo(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        ChangeHistory.Change change = ChangeHistory.redo();
        if (change == null) {
            source.sendFailure(Component.literal("Nothing to redo."));
            return 0;
        }

        autoWriteChangesIfEnabled(source);
        source.sendSuccess(() -> Component.literal("Redid: " + change.description()), false);
        return 1;
    }

    private static int generateChanges(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        int count = writeChangesFile(source);

        Path file = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName).resolve("changes.json");
        source.sendSuccess(() -> Component.literal("Wrote " + count + " change(s) to " + file), false);
        return count;
    }

    private static int setAutoGenerateChanges(CommandContext<CommandSourceStack> ctx, boolean enabled) {
        autoGenerateChanges = enabled;
        CommandSourceStack source = ctx.getSource();
        if (enabled)
            autoWriteChangesIfEnabled(source);

        source.sendSuccess(() -> Component.literal("Auto-generate changes.json is now " + (enabled ? "ON" : "OFF") + "."), false);
        return 1;
    }

    private static int setGenerateLocation(CommandContext<CommandSourceStack> ctx) {
        CommandSourceStack source = ctx.getSource();
        String name = StringArgumentType.getString(ctx, "name");
        if (name.isBlank() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            source.sendFailure(Component.literal("Invalid datapack name: \"" + name + "\" (no slashes, backslashes, or \"..\")."));
            return 0;
        }

        packName = name;
        source.sendSuccess(() -> Component.literal("Generated content will now be written to datapack \"" + packName + "\"."), false);
        return 1;
    }

    private static int writeChangesFile(CommandSourceStack source) {
        List<ChangeHistory.Change> history = ChangeHistory.chronological();

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        JsonArray array = new JsonArray();
        history.forEach(change -> array.add(change.description()));

        writeFile(datapackRoot.resolve("changes.json"), GSON.toJson(array));
        return history.size();
    }

    private static int infuseInventory(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        List<StackEdit> edits = new ArrayList<>();
        Inventory inventory = player.getInventory();
        for (NonNullList<ItemStack> list : List.of(inventory.items)) {
            for (int i = 0; i < list.size(); i++) {
                ItemStack stack = list.get(i);
                if (stack.isEmpty() || hasAnyProperty(stack, exclusions))
                    continue;
                if (!filter.test(BuiltInRegistries.ITEM.getKey(stack.getItem())))
                    continue;

                ItemStack after = InfusedPropertiesHelper.addProperty(stack, property);
                edits.add(new StackEdit(list, i, stack, after));
                list.set(i, after);
            }
        }

        recordStackEdits(source, edits, "Applied " + property.value().getRawName() + " to " + edits.size() + " item(s)");

        int finalChanged = edits.size();
        source.sendSuccess(() -> Component.literal("Applied " + property.value().getRawName() + " to " + finalChanged + " item(s)."), false);
        return finalChanged;
    }

    // Single-slot counterpart of infuseInventory: reuses the exact same property/exclusion/filter argument
    // infrastructure (buildPropertyWithExclusionsArgument), just scoped to one hotbar slot instead of the
    // whole inventory. InfusedPropertiesHelper.addProperty already operates one ItemStack at a time, so
    // narrowing to a single slot needed no new data-model support - only new command wiring.
    private static int infuseSlot(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        int slot = IntegerArgumentType.getInteger(ctx, "slot");
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        NonNullList<ItemStack> items = player.getInventory().items;
        ItemStack stack = items.get(slot - 1);

        if (stack.isEmpty()) {
            source.sendFailure(Component.literal("Hotbar slot " + slot + " is empty."));
            return 0;
        }
        if (hasAnyProperty(stack, exclusions)) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " already has an excluded property."));
            return 0;
        }
        if (!filter.test(BuiltInRegistries.ITEM.getKey(stack.getItem()))) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " does not match the filter."));
            return 0;
        }

        ItemStack after = InfusedPropertiesHelper.addProperty(stack, property);
        recordStackEdits(source, List.of(new StackEdit(items, slot - 1, stack, after)),
                "Applied " + property.value().getRawName() + " to hotbar slot " + slot);
        items.set(slot - 1, after);

        source.sendSuccess(() -> Component.literal("Applied " + property.value().getRawName() + " to hotbar slot " + slot + "."), false);
        return 1;
    }

    // Middle ground between infuseSlot (one slot) and infuseInventory (hotbar + main storage): only the 9
    // hotbar slots, which are items[0..8] in vanilla's Inventory layout.
    private static int infuseHotbar(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        List<StackEdit> edits = new ArrayList<>();
        NonNullList<ItemStack> items = player.getInventory().items;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = items.get(i);
            if (stack.isEmpty() || hasAnyProperty(stack, exclusions))
                continue;
            if (!filter.test(BuiltInRegistries.ITEM.getKey(stack.getItem())))
                continue;

            ItemStack after = InfusedPropertiesHelper.addProperty(stack, property);
            edits.add(new StackEdit(items, i, stack, after));
            items.set(i, after);
        }

        recordStackEdits(source, edits, "Applied " + property.value().getRawName() + " to " + edits.size() + " item(s)");

        int finalChanged = edits.size();
        source.sendSuccess(() -> Component.literal("Applied " + property.value().getRawName() + " to " + finalChanged + " item(s)."), false);
        return finalChanged;
    }

    // Top-level "dormant" command: grants dormant potential for <property> to matching held items by
    // writing their item IDs into the property's dormant-property tag file - the same write "generate" does
    // (derived from currently infused properties) and "infuse all ... where" does (registry-wide), just
    // scoped to the player's inventory/slot/hotbar and driven by an explicitly chosen property instead.
    // Does not touch the live ItemStack, so no "generate" run is required beforehand.
    private static int dormantInventory(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        List<TagEdit> edits = new ArrayList<>();
        Inventory inventory = player.getInventory();
        for (NonNullList<ItemStack> list : List.of(inventory.items)) {
            for (ItemStack stack : list) {
                if (stack.isEmpty() || hasAnyProperty(stack, exclusions))
                    continue;
                ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
                if (!filter.test(itemId))
                    continue;
                if (writeDormantTag(datapackRoot, propertyId, itemId))
                    edits.add(new TagEdit(datapackRoot, propertyId, itemId));
            }
        }

        recordTagEdits(source, edits, "Added " + edits.size() + " item(s) to the dormant tag for " + property.value().getRawName());

        int finalWritten = edits.size();
        source.sendSuccess(() -> Component.literal("Added " + finalWritten + " item(s) to the dormant tag for "
                + property.value().getRawName() + " in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalWritten;
    }

    private static int dormantSlot(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        int slot = IntegerArgumentType.getInteger(ctx, "slot");
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        NonNullList<ItemStack> items = player.getInventory().items;
        ItemStack stack = items.get(slot - 1);

        if (stack.isEmpty()) {
            source.sendFailure(Component.literal("Hotbar slot " + slot + " is empty."));
            return 0;
        }
        if (hasAnyProperty(stack, exclusions)) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " already has an excluded property."));
            return 0;
        }
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (!filter.test(itemId)) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " does not match the filter."));
            return 0;
        }

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        if (!writeDormantTag(datapackRoot, propertyId, itemId)) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " is already in the dormant tag for " + property.value().getRawName() + "."));
            return 0;
        }

        recordTagEdits(source, List.of(new TagEdit(datapackRoot, propertyId, itemId)),
                "Added hotbar slot " + slot + " item to the dormant tag for " + property.value().getRawName());

        source.sendSuccess(() -> Component.literal("Added " + itemId + " to the dormant tag for " + property.value().getRawName()
                + " in datapack \"" + packName + "\". Run /reload to apply."), false);
        return 1;
    }

    // Middle ground between dormantSlot (one slot) and dormantInventory (hotbar + main storage): only the 9
    // hotbar slots, which are items[0..8] in vanilla's Inventory layout.
    private static int dormantHotbar(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        List<TagEdit> edits = new ArrayList<>();
        NonNullList<ItemStack> items = player.getInventory().items;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = items.get(i);
            if (stack.isEmpty() || hasAnyProperty(stack, exclusions))
                continue;
            ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
            if (!filter.test(itemId))
                continue;
            if (writeDormantTag(datapackRoot, propertyId, itemId))
                edits.add(new TagEdit(datapackRoot, propertyId, itemId));
        }

        recordTagEdits(source, edits, "Added " + edits.size() + " item(s) to the dormant tag for " + property.value().getRawName());

        int finalWritten = edits.size();
        source.sendSuccess(() -> Component.literal("Added " + finalWritten + " item(s) to the dormant tag for "
                + property.value().getRawName() + " in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalWritten;
    }

    private static int removeInfusionInventory(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        List<Holder<Property>> exclusions = readExclusions(ctx);
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        List<StackEdit> edits = new ArrayList<>();
        Inventory inventory = player.getInventory();
        for (NonNullList<ItemStack> list : List.of(inventory.items)) {
            for (int i = 0; i < list.size(); i++) {
                ItemStack stack = list.get(i);
                if (stack.isEmpty() || hasAnyProperty(stack, exclusions))
                    continue;
                if (!filter.test(BuiltInRegistries.ITEM.getKey(stack.getItem())))
                    continue;
                if (!InfusedPropertiesHelper.hasInfusedProperty(stack, property))
                    continue;

                ItemStack after = InfusedPropertiesHelper.removeProperty(stack, property);
                edits.add(new StackEdit(list, i, stack, after));
                list.set(i, after);
            }
        }

        recordStackEdits(source, edits, "Removed " + property.value().getRawName() + " from " + edits.size() + " item(s)");

        int finalChanged = edits.size();
        source.sendSuccess(() -> Component.literal("Removed " + property.value().getRawName() + " from " + finalChanged + " item(s)."), false);
        return finalChanged;
    }

    private static int removeInfusionInventoryAll(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();

        List<StackEdit> edits = new ArrayList<>();
        Inventory inventory = player.getInventory();
        for (NonNullList<ItemStack> list : List.of(inventory.items)) {
            for (int i = 0; i < list.size(); i++) {
                ItemStack stack = list.get(i);
                if (stack.isEmpty() || InfusedPropertiesHelper.getInfusedProperties(stack).isEmpty())
                    continue;

                ItemStack after = InfusedPropertiesHelper.clearAllInfusions(stack);
                edits.add(new StackEdit(list, i, stack, after));
                list.set(i, after);
            }
        }

        recordStackEdits(source, edits, "Cleared all infusions from " + edits.size() + " item(s)");

        int finalChanged = edits.size();
        source.sendSuccess(() -> Component.literal("Cleared all infusions from " + finalChanged + " item(s)."), false);
        return finalChanged;
    }

    private static int removeInfusionInventorySlot(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        int slot = IntegerArgumentType.getInteger(ctx, "slot");
        NonNullList<ItemStack> items = player.getInventory().items;
        ItemStack stack = items.get(slot - 1);

        if (stack.isEmpty()) {
            source.sendFailure(Component.literal("Hotbar slot " + slot + " is empty."));
            return 0;
        }
        if (InfusedPropertiesHelper.getInfusedProperties(stack).isEmpty()) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " has no infused properties."));
            return 0;
        }

        ItemStack after = InfusedPropertiesHelper.clearAllInfusions(stack);
        recordStackEdits(source, List.of(new StackEdit(items, slot - 1, stack, after)), "Cleared all infusions from hotbar slot " + slot);
        items.set(slot - 1, after);

        source.sendSuccess(() -> Component.literal("Cleared all infusions from hotbar slot " + slot + "."), false);
        return 1;
    }

    // Selective counterpart of removeInfusionInventorySlot: InfusedPropertiesHelper.removeProperty already
    // supports targeting a single property (removeInfusionInventory uses it the same way, just across the
    // whole inventory), so "slot <1-9> <property>" needed no new data-model support either. The bare
    // "slot <1-9>" (clear everything) is left exactly as-is; this is purely an additional, more targeted path.
    private static int removeInfusionInventorySlotProperty(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        int slot = IntegerArgumentType.getInteger(ctx, "slot");
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        NonNullList<ItemStack> items = player.getInventory().items;
        ItemStack stack = items.get(slot - 1);

        if (stack.isEmpty()) {
            source.sendFailure(Component.literal("Hotbar slot " + slot + " is empty."));
            return 0;
        }
        if (!InfusedPropertiesHelper.hasInfusedProperty(stack, property)) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " does not have " + property.value().getRawName() + "."));
            return 0;
        }

        ItemStack after = InfusedPropertiesHelper.removeProperty(stack, property);
        recordStackEdits(source, List.of(new StackEdit(items, slot - 1, stack, after)),
                "Removed " + property.value().getRawName() + " from hotbar slot " + slot);
        items.set(slot - 1, after);

        source.sendSuccess(() -> Component.literal("Removed " + property.value().getRawName() + " from hotbar slot " + slot + "."), false);
        return 1;
    }

    private static List<Holder<Property>> readExclusions(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        List<Holder<Property>> exclusions = new ArrayList<>();
        for (int i = 0; i < MAX_EXCLUSIONS; i++) {
            try {
                exclusions.add(ResourceArgument.getResource(ctx, "excluded" + i, AlchemancyProperties.REGISTRY_KEY));
            } catch (IllegalArgumentException e) {
                break;
            }
        }
        return exclusions;
    }

    private static boolean hasAnyProperty(ItemStack stack, List<Holder<Property>> properties) {
        for (Holder<Property> property : properties) {
            if (InfusedPropertiesHelper.hasProperty(stack, property))
                return true;
        }
        return false;
    }

    private static List<Holder<Property>> readInteractionProperties(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        List<Holder<Property>> properties = new ArrayList<>();
        for (int i = 0; i < MAX_INTERACTION_PROPERTIES; i++) {
            try {
                properties.add(ResourceArgument.getResource(ctx, "prop" + i, AlchemancyProperties.REGISTRY_KEY));
            } catch (IllegalArgumentException e) {
                break;
            }
        }
        return properties;
    }

    private static int interactionAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        List<ResourceLocation> propertyIds = toIds(readInteractionProperties(ctx));
        List<ResourceLocation> resultIds = readInteractionResult(ctx);

        writeInteractionRecipe(source, "alchemancy:forged_property", "interactions", propertyIds, resultIds);
        return 1;
    }

    // "becomes <result>" yields a single-element result; "becomes null" yields an empty one, matching
    // cancel-style recipes like buoyant_dense_cancel.json where the matched properties simply vanish.
    private static List<ResourceLocation> readInteractionResult(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        try {
            Holder<Property> result = ResourceArgument.getResource(ctx, "result", AlchemancyProperties.REGISTRY_KEY);
            return List.of(result.unwrapKey().orElseThrow().location());
        } catch (IllegalArgumentException e) {
            return List.of();
        }
    }

    // Removal identifies the complete interaction (properties + result) and deletes the exact recipe file
    // the equivalent "add" would have written, rather than authoring a separate "cancel" rule.
    private static int interactionRemove(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        List<ResourceLocation> propertyIds = toIds(readInteractionProperties(ctx));
        List<ResourceLocation> resultIds = readInteractionResult(ctx);

        return deleteInteractionRecipe(source, "interactions", propertyIds, resultIds);
    }

    // Writes the real alchemancy:property_warp schema into data/alchemancy/recipe/property/warped/ - unlike
    // "interaction" (alchemancy:forged_property, which is many-properties-to-one-result), a warp is
    // one-trigger-property-to-many-results, confirmed against files like spiking.json (properties=[spiking],
    // result=[bouncy, slippery]).
    private static int warpedAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Holder<Property> trigger = ResourceArgument.getResource(ctx, "trigger", AlchemancyProperties.REGISTRY_KEY);
        List<ResourceLocation> propertyIds = List.of(trigger.unwrapKey().orElseThrow().location());
        List<ResourceLocation> resultIds = readWarpResults(ctx);

        writeInteractionRecipe(source, "alchemancy:property_warp", "warped", propertyIds, resultIds);
        return 1;
    }

    private static int warpedRemove(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Holder<Property> trigger = ResourceArgument.getResource(ctx, "trigger", AlchemancyProperties.REGISTRY_KEY);
        List<ResourceLocation> propertyIds = List.of(trigger.unwrapKey().orElseThrow().location());
        List<ResourceLocation> resultIds = readWarpResults(ctx);

        return deleteInteractionRecipe(source, "warped", propertyIds, resultIds);
    }

    private static List<ResourceLocation> toIds(List<Holder<Property>> properties) {
        return properties.stream()
                .map(property -> property.unwrapKey().orElseThrow().location())
                .distinct()
                .collect(Collectors.toList());
    }

    // Writes an "alchemancy:item_transmutation" recipe - confirmed against the real Alchemancy mod's own
    // shipped files (e.g. data/alchemancy/recipe/dreamsteel_ingot.json: catalyst={item: netherite_ingot},
    // result={count: 1, id: dreamsteel_ingot}) - into recipe/transmutation/, matching its own folder layout.
    private static int transmutationAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ItemInput catalyst = ItemArgument.getItem(ctx, "catalyst");
        ItemInput result = ItemArgument.getItem(ctx, "result");
        int count = getOptionalInt(ctx, "count", 1);

        ResourceLocation catalystId = BuiltInRegistries.ITEM.getKey(catalyst.getItem());
        ResourceLocation resultId = BuiltInRegistries.ITEM.getKey(result.getItem());

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        String fileName = catalystId.getPath() + "_becomes_" + resultId.getPath();
        Path file = datapackRoot.resolve("data").resolve(INTERACTION_NAMESPACE)
                .resolve("recipe").resolve("transmutation").resolve(fileName + ".json");

        JsonObject json = new JsonObject();
        json.addProperty("type", "alchemancy:item_transmutation");
        JsonObject catalystObj = new JsonObject();
        catalystObj.addProperty("item", catalystId.toString());
        json.add("catalyst", catalystObj);
        JsonObject resultObj = new JsonObject();
        resultObj.addProperty("count", count);
        resultObj.addProperty("id", resultId.toString());
        json.add("result", resultObj);

        String previousContent = readFileIfExists(file);
        String newContent = GSON.toJson(json);
        writeFile(file, newContent);

        pushChange(source, new ChangeHistory.Change("Wrote transmutation recipe \"" + fileName + "\"",
                () -> {
                    if (previousContent == null)
                        deleteFileQuietly(file);
                    else
                        writeFile(file, previousContent);
                },
                () -> writeFile(file, newContent)));

        source.sendSuccess(() -> Component.literal("Wrote transmutation recipe \"" + fileName
                + "\" to datapack \"" + packName + "\". Run /reload to apply."), false);
        return 1;
    }

    private static int getOptionalInt(CommandContext<CommandSourceStack> ctx, String name, int fallback) {
        try {
            return IntegerArgumentType.getInteger(ctx, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    // Writes an "alchemancy:forged_item" recipe - confirmed against the real Alchemancy mod's own shipped
    // files (e.g. data/alchemancy/recipe/forged_items/torch.json: properties=[burning], catalyst={item:
    // stick}, result={count: 1, id: torch}) - into recipe/forged_items/, matching its own folder layout.
    // catalyst is genuinely optional in the schema, even though every shipped example includes one.
    private static int forgeItemAdd(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        List<ResourceLocation> propertyIds = toIds(readForgeItemProperties(ctx));
        ResourceLocation catalystId = readOptionalCatalyst(ctx);
        ItemInput result = ItemArgument.getItem(ctx, "result");
        ResourceLocation resultId = BuiltInRegistries.ITEM.getKey(result.getItem());
        int count = getOptionalInt(ctx, "count", 1);

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        String propertiesPart = propertyIds.stream().map(ResourceLocation::getPath).collect(Collectors.joining("_and_"));
        String catalystPart = catalystId != null ? "_with_" + catalystId.getPath() : "";
        String fileName = propertiesPart + catalystPart + "_becomes_" + resultId.getPath();
        Path file = datapackRoot.resolve("data").resolve(INTERACTION_NAMESPACE)
                .resolve("recipe").resolve("forged_items").resolve(fileName + ".json");

        JsonObject json = new JsonObject();
        json.addProperty("type", "alchemancy:forged_item");
        JsonArray propertiesArray = new JsonArray();
        propertyIds.forEach(id -> propertiesArray.add(id.toString()));
        json.add("properties", propertiesArray);
        if (catalystId != null) {
            JsonObject catalystObj = new JsonObject();
            catalystObj.addProperty("item", catalystId.toString());
            json.add("catalyst", catalystObj);
        }
        JsonObject resultObj = new JsonObject();
        resultObj.addProperty("count", count);
        resultObj.addProperty("id", resultId.toString());
        json.add("result", resultObj);

        String previousContent = readFileIfExists(file);
        String newContent = GSON.toJson(json);
        writeFile(file, newContent);

        pushChange(source, new ChangeHistory.Change("Wrote forge_item recipe \"" + fileName + "\"",
                () -> {
                    if (previousContent == null)
                        deleteFileQuietly(file);
                    else
                        writeFile(file, previousContent);
                },
                () -> writeFile(file, newContent)));

        source.sendSuccess(() -> Component.literal("Wrote forge_item recipe \"" + fileName
                + "\" to datapack \"" + packName + "\". Run /reload to apply."), false);
        return 1;
    }

    private static List<Holder<Property>> readForgeItemProperties(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        List<Holder<Property>> properties = new ArrayList<>();
        for (int i = 0; i < MAX_FORGE_ITEM_PROPERTIES; i++) {
            try {
                properties.add(ResourceArgument.getResource(ctx, "prop" + i, AlchemancyProperties.REGISTRY_KEY));
            } catch (IllegalArgumentException e) {
                break;
            }
        }
        return properties;
    }

    private static ResourceLocation readOptionalCatalyst(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        try {
            ItemInput catalyst = ItemArgument.getItem(ctx, "catalyst");
            return BuiltInRegistries.ITEM.getKey(catalyst.getItem());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // Writes an "alchemancy:forged_property" recipe under data/<INTERACTION_NAMESPACE>/recipe/property/
    // <category>/, with "properties" set to exactly the property chain before "becomes" and "result" set to
    // exactly what follows it (empty for "becomes null") - a direct 1:1 mapping onto the JSON, matching
    // files like antigrav_cancels_heavy.json (properties=[antigrav, heavy], result=[antigrav]). The file
    // name is derived purely from the properties+result signature, so "remove" given the same arguments
    // targets the exact file "add" would have written. Always written under this mod's own namespace so
    // custom recipes never collide with the real Alchemancy mod's own files.
    private static void writeInteractionRecipe(CommandSourceStack source, String type, String category, List<ResourceLocation> propertyIds, List<ResourceLocation> resultIds) {
        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        String fileName = interactionFileName(propertyIds, resultIds);
        Path file = interactionFilePath(datapackRoot, category, fileName);

        JsonObject json = new JsonObject();
        json.addProperty("type", type);
        JsonArray propertiesArray = new JsonArray();
        propertyIds.forEach(id -> propertiesArray.add(id.toString()));
        json.add("properties", propertiesArray);
        JsonArray resultArray = new JsonArray();
        resultIds.forEach(id -> resultArray.add(id.toString()));
        json.add("result", resultArray);

        String previousContent = readFileIfExists(file);
        String newContent = GSON.toJson(json);
        writeFile(file, newContent);

        pushChange(source, new ChangeHistory.Change("Wrote " + category + " recipe \"" + fileName + "\"",
                () -> {
                    if (previousContent == null)
                        deleteFileQuietly(file);
                    else
                        writeFile(file, previousContent);
                },
                () -> writeFile(file, newContent)));

        source.sendSuccess(() -> Component.literal("Wrote " + category + " recipe \"" + fileName
                + "\" to datapack \"" + packName + "\". Run /reload to apply."), false);
    }

    private static int deleteInteractionRecipe(CommandSourceStack source, String category, List<ResourceLocation> propertyIds, List<ResourceLocation> resultIds) {
        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        String fileName = interactionFileName(propertyIds, resultIds);
        Path file = interactionFilePath(datapackRoot, category, fileName);

        String previousContent = readFileIfExists(file);
        if (previousContent == null) {
            source.sendFailure(Component.literal("No " + category + " recipe \"" + fileName + "\" exists to remove."));
            return 0;
        }

        deleteFileQuietly(file);

        pushChange(source, new ChangeHistory.Change("Removed " + category + " recipe \"" + fileName + "\"",
                () -> writeFile(file, previousContent),
                () -> deleteFileQuietly(file)));

        source.sendSuccess(() -> Component.literal("Removed " + category + " recipe \"" + fileName
                + "\" from datapack \"" + packName + "\". Run /reload to apply."), false);
        return 1;
    }

    private static String interactionFileName(List<ResourceLocation> propertyIds, List<ResourceLocation> resultIds) {
        String propertiesPart = propertyIds.stream().map(ResourceLocation::getPath).collect(Collectors.joining("_and_"));
        String resultPart = resultIds.isEmpty()
                ? "null"
                : resultIds.stream().map(ResourceLocation::getPath).collect(Collectors.joining("_and_"));
        return propertiesPart + "_becomes_" + resultPart;
    }

    private static Path interactionFilePath(Path datapackRoot, String category, String fileName) {
        return datapackRoot.resolve("data").resolve(INTERACTION_NAMESPACE)
                .resolve("recipe").resolve("property").resolve(category).resolve(fileName + ".json");
    }

    private static String readFileIfExists(Path file) {
        if (!Files.exists(file))
            return null;

        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void writeFile(Path file, String content) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, content);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void deleteFileQuietly(Path file) {
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static int generate(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        int slot = IntegerArgumentType.getInteger(ctx, "slot");
        ItemStack stack = player.getInventory().items.get(slot - 1);

        if (stack.isEmpty()) {
            source.sendFailure(Component.literal("Hotbar slot " + slot + " is empty."));
            return 0;
        }
        if (InfusedPropertiesHelper.getInfusedProperties(stack).isEmpty()) {
            source.sendFailure(Component.literal(stack.getHoverName().getString() + " has no infused properties."));
            return 0;
        }

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);
        List<TagEdit> edits = writeDormantTagsForStack(datapackRoot, stack);
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        recordTagEdits(source, edits, "Wrote " + edits.size() + " dormant property tag(s) for " + itemId);

        int finalWritten = edits.size();
        source.sendSuccess(() -> Component.literal("Wrote " + itemId + " into " + finalWritten
                + " dormant property tag(s) in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalWritten;
    }

    private static int generateInventory(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        ServerPlayer player = source.getPlayerOrException();
        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        List<TagEdit> edits = new ArrayList<>();
        int itemsTouched = 0;
        Inventory inventory = player.getInventory();
        for (NonNullList<ItemStack> list : List.of(inventory.items)) {
            for (ItemStack stack : list) {
                if (stack.isEmpty())
                    continue;

                List<TagEdit> forStack = writeDormantTagsForStack(datapackRoot, stack);
                if (!forStack.isEmpty()) {
                    edits.addAll(forStack);
                    itemsTouched++;
                }
            }
        }

        int finalItemsTouched = itemsTouched;
        recordTagEdits(source, edits, "Wrote " + edits.size() + " dormant property tag(s) from " + finalItemsTouched + " item(s)");

        int finalWritten = edits.size();
        source.sendSuccess(() -> Component.literal("Wrote " + finalWritten + " dormant property tag(s) from "
                + finalItemsTouched + " item(s) in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalWritten;
    }

    private static List<TagEdit> writeDormantTagsForStack(Path datapackRoot, ItemStack stack) {
        List<Holder<Property>> infused = InfusedPropertiesHelper.getInfusedProperties(stack);
        if (infused.isEmpty())
            return List.of();

        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(stack.getItem());
        List<TagEdit> edits = new ArrayList<>();
        for (Holder<Property> property : infused) {
            ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
            if (writeDormantTag(datapackRoot, propertyId, itemId))
                edits.add(new TagEdit(datapackRoot, propertyId, itemId));
        }
        return edits;
    }

    // Registry-wide: adds every item matching the filter to the property's dormant-property tag file,
    // without touching any live ItemStack. This is the batch/content-authoring counterpart of "generate".
    private static int infuseAll(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        ensurePackMeta(datapackRoot);

        List<TagEdit> edits = new ArrayList<>();
        for (ResourceLocation itemId : BuiltInRegistries.ITEM.keySet()) {
            if (filter.test(itemId) && writeDormantTag(datapackRoot, propertyId, itemId))
                edits.add(new TagEdit(datapackRoot, propertyId, itemId));
        }

        recordTagEdits(source, edits, "Added " + edits.size() + " item(s) to the dormant tag for " + property.value().getRawName());

        int finalWritten = edits.size();
        source.sendSuccess(() -> Component.literal("Added " + finalWritten + " item(s) to the dormant tag for "
                + property.value().getRawName() + " in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalWritten;
    }

    // Undoes an infusion wherever it currently applies to a matching item: strips the live infusion if the
    // executing player is holding it, and removes the item from the property's dormant tag file if present.
    // Which of those actually happens depends entirely on the matched item's own current state, not on a
    // scope the caller has to pick up front.
    private static int infuseRemoveByFilter(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        CommandSourceStack source = ctx.getSource();
        Holder<Property> property = ResourceArgument.getResource(ctx, "property", AlchemancyProperties.REGISTRY_KEY);
        ResourceLocation propertyId = property.unwrapKey().orElseThrow().location();
        Predicate<ResourceLocation> filter = readFilterPredicate(ctx);

        List<StackEdit> stackEdits = new ArrayList<>();
        if (source.getEntity() instanceof ServerPlayer player) {
            Inventory inventory = player.getInventory();
            for (NonNullList<ItemStack> list : List.of(inventory.items)) {
                for (int i = 0; i < list.size(); i++) {
                    ItemStack stack = list.get(i);
                    if (stack.isEmpty())
                        continue;
                    if (!filter.test(BuiltInRegistries.ITEM.getKey(stack.getItem())))
                        continue;
                    if (!InfusedPropertiesHelper.hasInfusedProperty(stack, property))
                        continue;

                    ItemStack after = InfusedPropertiesHelper.removeProperty(stack, property);
                    stackEdits.add(new StackEdit(list, i, stack, after));
                    list.set(i, after);
                }
            }
        }

        Path datapackRoot = source.getServer().getWorldPath(LevelResource.DATAPACK_DIR).resolve(packName);
        List<TagEdit> tagEdits = new ArrayList<>();
        for (ResourceLocation itemId : BuiltInRegistries.ITEM.keySet()) {
            if (filter.test(itemId) && removeDormantTag(datapackRoot, propertyId, itemId))
                tagEdits.add(new TagEdit(datapackRoot, propertyId, itemId));
        }

        if (!stackEdits.isEmpty() || !tagEdits.isEmpty()) {
            pushChange(source, new ChangeHistory.Change(
                    "Removed " + property.value().getRawName() + " from " + stackEdits.size() + " held item(s) and "
                            + tagEdits.size() + " dormant tag entr(ies)",
                    () -> {
                        stackEdits.forEach(edit -> edit.list().set(edit.index(), edit.before()));
                        tagEdits.forEach(edit -> writeDormantTag(edit.datapackRoot(), edit.propertyId(), edit.itemId()));
                    },
                    () -> {
                        stackEdits.forEach(edit -> edit.list().set(edit.index(), edit.after()));
                        tagEdits.forEach(edit -> removeDormantTag(edit.datapackRoot(), edit.propertyId(), edit.itemId()));
                    }));
        }

        int finalLiveChanged = stackEdits.size();
        int finalTagChanged = tagEdits.size();
        source.sendSuccess(() -> Component.literal("Removed " + property.value().getRawName() + " from " + finalLiveChanged
                + " held item(s) and " + finalTagChanged + " dormant tag entr(ies) in datapack \"" + packName + "\". Run /reload to apply."), false);
        return finalLiveChanged + finalTagChanged;
    }

    private static boolean writeDormantTag(Path datapackRoot, ResourceLocation propertyId, ResourceLocation itemId) {
        ResourceLocation tagId = ResourceLocation.fromNamespaceAndPath(propertyId.getNamespace(), "dormant_properties/" + propertyId.getPath());
        Path file = datapackRoot.resolve("data").resolve(tagId.getNamespace()).resolve("tags").resolve("item").resolve(tagId.getPath() + ".json");

        JsonObject json;
        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                json = JsonParser.parseReader(reader).getAsJsonObject();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            json = new JsonObject();
            json.addProperty("replace", false);
            json.add("values", new JsonArray());
        }

        JsonArray values = json.getAsJsonArray("values");
        String itemString = itemId.toString();
        for (JsonElement element : values) {
            if (element.getAsString().equals(itemString))
                return false;
        }
        values.add(itemString);

        try {
            Files.createDirectories(file.getParent());
            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(json, writer);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return true;
    }

    private static boolean removeDormantTag(Path datapackRoot, ResourceLocation propertyId, ResourceLocation itemId) {
        ResourceLocation tagId = ResourceLocation.fromNamespaceAndPath(propertyId.getNamespace(), "dormant_properties/" + propertyId.getPath());
        Path file = datapackRoot.resolve("data").resolve(tagId.getNamespace()).resolve("tags").resolve("item").resolve(tagId.getPath() + ".json");
        if (!Files.exists(file))
            return false;

        JsonObject json;
        try (Reader reader = Files.newBufferedReader(file)) {
            json = JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        JsonArray values = json.getAsJsonArray("values");
        String itemString = itemId.toString();
        JsonArray updated = new JsonArray();
        boolean removed = false;
        for (JsonElement element : values) {
            if (element.getAsString().equals(itemString)) {
                removed = true;
                continue;
            }
            updated.add(element);
        }
        if (!removed)
            return false;

        json.add("values", updated);
        try (Writer writer = Files.newBufferedWriter(file)) {
            GSON.toJson(json, writer);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return true;
    }

    private static void ensurePackMeta(Path datapackRoot) {
        Path meta = datapackRoot.resolve("pack.mcmeta");
        if (Files.exists(meta))
            return;

        JsonObject pack = new JsonObject();
        pack.addProperty("pack_format", PACK_FORMAT);
        pack.addProperty("description", "Alchemancy Essentials - generated dormant properties");
        JsonObject root = new JsonObject();
        root.add("pack", pack);

        try {
            Files.createDirectories(datapackRoot);
            try (Writer writer = Files.newBufferedWriter(meta)) {
                GSON.toJson(root, writer);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
