package kr.holycookeys.fastcraft;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Collectors;

public final class FastCraftPlugin extends JavaPlugin implements Listener, TabCompleter {
    private static final int PAGE_SIZE = 45;
    private final Map<String, Material> names = new HashMap<>();
    private final Map<Material, String> koreanNames = new EnumMap<>(Material.class);
    private final List<Recipe> recipes = new ArrayList<>();
    private final Set<UUID> awaitingSearch = new HashSet<>();

    @Override public void onEnable() {
        loadNames();
        refreshRecipes();
        Bukkit.getPluginManager().registerEvents(this, this);
        PluginCommand command = Objects.requireNonNull(getCommand("제작"), "plugin.yml에 제작 명령어가 없습니다.");
        command.setExecutor(this::execute);
        command.setTabCompleter(this);
        getLogger().info("FastCraft 1.1.1 활성화: 제작법 " + recipes.size() + "개");
    }

    private void loadNames() {
        try (var in = getResource("ko_items.tsv")) {
            if (in == null) return;
            try (var reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    String[] p = line.split("\\t", 2);
                    if (p.length != 2) continue;
                    Material m = Material.matchMaterial(p[0].trim());
                    if (m != null && m.isItem() && !m.isAir()) {
                        names.put(normalize(p[1]), m);
                        names.put(normalize(p[0]), m);
                        koreanNames.putIfAbsent(m, p[1].trim());
                    }
                }
            }
        } catch (Exception e) {
            getLogger().warning("한국어 아이템 이름을 읽지 못했습니다: " + e.getMessage());
        }
    }

    private void refreshRecipes() {
        recipes.clear();
        Set<Material> seen = EnumSet.noneOf(Material.class);
        Iterator<Recipe> it = Bukkit.recipeIterator();
        while (it.hasNext()) {
            Recipe r = it.next();
            if (!(r instanceof ShapedRecipe) && !(r instanceof ShapelessRecipe)) continue;
            ItemStack result = r.getResult();
            if (result == null || result.getType().isAir() || !result.getType().isItem()) continue;
            if (seen.add(result.getType())) recipes.add(r);
        }
        recipes.sort(Comparator.comparing(r -> itemName(r.getResult().getType()), String.CASE_INSENSITIVE_ORDER));
    }

    private boolean execute(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage("이 명령어는 게임 안에서 플레이어만 사용할 수 있습니다.");
            return true;
        }
        if (!player.hasPermission("fastcraft.use")) {
            player.sendMessage(ChatColor.RED + "이 명령어를 사용할 권한이 없습니다.");
            return true;
        }
        if (args.length == 0) {
            openList(player, 0);
            return true;
        }

        String query = String.join(" ", args).trim();
        Material exact = names.get(normalize(query));
        if (exact == null) exact = Material.matchMaterial(query.replace(' ', '_'));
        final Material target = exact;
        List<Recipe> matches = recipes.stream()
                .filter(r -> target == null
                        ? normalize(itemName(r.getResult().getType())).contains(normalize(query))
                        : r.getResult().getType() == target)
                .toList();
        if (matches.isEmpty()) {
            player.sendMessage(ChatColor.RED + "해당 아이템의 제작법을 찾을 수 없습니다: " + query);
            player.sendMessage(ChatColor.GRAY + "/제작 으로 제작 가능한 아이템 목록을 확인하세요.");
            return true;
        }
        if (matches.size() > 1) {
            player.sendMessage(ChatColor.YELLOW + "검색 결과가 여러 개입니다. 정확한 아이템 이름을 입력하세요.");
            matches.stream().limit(10).forEach(r -> player.sendMessage(ChatColor.GRAY + " - " + itemName(r.getResult().getType())));
            return true;
        }
        openDetails(player, matches.get(0), 0, recipes);
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) return List.of();
        String q = normalize(args[0]);
        return recipes.stream().map(r -> itemName(r.getResult().getType()))
                .filter(n -> normalize(n).contains(q)).distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER).limit(50).toList();
    }

    private void openList(Player player, int page) { openList(player, page, recipes); }

    private void openList(Player player, int page, List<Recipe> shownRecipes) {
        int max = Math.max(0, (shownRecipes.size() - 1) / PAGE_SIZE);
        page = Math.max(0, Math.min(page, max));
        MenuHolder holder = new MenuHolder(MenuType.LIST, page, null);
        holder.recipes = shownRecipes;
        Inventory inv = Bukkit.createInventory(holder, 54, ChatColor.DARK_GREEN + "제작 아이템 검색");
        holder.inventory = inv;
        int start = page * PAGE_SIZE, end = Math.min(start + PAGE_SIZE, shownRecipes.size());
        for (int i = start; i < end; i++) {
            Recipe recipe = shownRecipes.get(i);
            ItemStack icon = recipe.getResult().clone();
            boolean craftable = canCraft(player, recipe);
            ItemMeta meta = icon.getItemMeta();
            if (meta != null) {
                meta.displayName(translatedName(icon.getType()).color(craftable ? NamedTextColor.GREEN : NamedTextColor.DARK_GRAY));
                meta.lore(List.of(
                        Component.text(craftable ? "제작 가능" : "재료 부족 - 제작 불가", craftable ? NamedTextColor.GREEN : NamedTextColor.RED),
                        Component.text("클릭하여 조합법 확인", NamedTextColor.GRAY),
                        Component.text("아이템 " + (i + 1) + " / " + shownRecipes.size(), NamedTextColor.DARK_GRAY)));
                icon.setItemMeta(meta);
            }
            if (!craftable) icon.setType(Material.GRAY_DYE);
            inv.setItem(i - start, icon);
        }
        inv.setItem(45, button(Material.ARROW, ChatColor.YELLOW + "이전 페이지", "이전 목록"));
        inv.setItem(48, button(Material.OAK_SIGN, ChatColor.AQUA + "아이템 검색", "클릭 후 채팅창에 이름 입력"));
        inv.setItem(49, button(Material.BOOK, ChatColor.GOLD + "페이지 " + (page + 1) + " / " + (max + 1), "검색 결과 " + shownRecipes.size() + "개"));
        inv.setItem(50, button(Material.BARRIER, ChatColor.RED + "창 종료", "제작 창을 닫습니다."));
        inv.setItem(53, button(Material.ARROW, ChatColor.YELLOW + "다음 페이지", "다음 목록"));
        player.openInventory(inv);
    }

    private void openDetails(Player player, Recipe recipe, int page) {
        openDetails(player, recipe, page, returnRecipes);
    }

    private void openDetails(Player player, Recipe recipe, int page, List<Recipe> returnRecipes) {
        MenuHolder holder = new MenuHolder(MenuType.DETAIL, page, recipe);
        holder.recipes = returnRecipes;
        Inventory inv = Bukkit.createInventory(holder, 54, ChatColor.DARK_GREEN + "조합법 / 재료 안내");
        holder.inventory = inv;

        ItemStack output = recipe.getResult().clone();
        ItemMeta outputMeta = output.getItemMeta();
        if (outputMeta != null) {
            outputMeta.displayName(translatedName(output.getType()).color(NamedTextColor.GREEN));
            outputMeta.lore(List.of(
                    Component.text("완성 수량: " + output.getAmount() + "개", NamedTextColor.GRAY),
                    Component.text("왼쪽 조합법의 재료가 필요합니다.", NamedTextColor.GRAY)));
            output.setItemMeta(outputMeta);
        }
        inv.setItem(25, output);

        if (recipe instanceof ShapedRecipe shaped) {
            String[] shape = shaped.getShape();
            Map<Character, Integer> counts = new HashMap<>();
            for (String row : shape) for (char key : row.toCharArray())
                if (key != ' ') counts.merge(key, 1, Integer::sum);
            Map<Character, RecipeChoice> choices = shaped.getChoiceMap();
            for (int row = 0; row < shape.length && row < 3; row++) {
                String line = shape[row];
                for (int col = 0; col < line.length() && col < 3; col++) {
                    char key = line.charAt(col);
                    RecipeChoice choice = choices.get(key);
                    if (key == ' ' || choice == null) continue;
                    ItemStack icon = representative(choice);
                    if (icon == null) continue;
                    ItemMeta meta = icon.getItemMeta();
                    if (meta != null) {
                        meta.displayName(translatedName(icon.getType()));
                        meta.lore(List.of(Component.text("조합 위치: " + (row + 1) + "행 " + (col + 1) + "열", NamedTextColor.GRAY),
                                Component.text("총 필요 수량: " + counts.getOrDefault(key, 1) + "개", NamedTextColor.YELLOW)));
                        icon.setItemMeta(meta);
                    }
                    inv.setItem(10 + row * 9 + col, icon);
                }
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            int[] gridSlots = {10, 11, 12, 19, 20, 21, 28, 29, 30};
            int index = 0;
            for (RecipeChoice choice : shapeless.getChoiceList()) {
                if (index >= gridSlots.length) break;
                ItemStack icon = representative(choice);
                if (icon != null) {
                    ItemMeta meta = icon.getItemMeta();
                    if (meta != null) {
                        meta.displayName(translatedName(icon.getType()));
                        icon.setItemMeta(meta);
                    }
                    inv.setItem(gridSlots[index++], icon);
                }
            }
        }

        boolean craftable = canCraft(player, recipe);
        inv.setItem(23, button(Material.ARROW, ChatColor.YELLOW + "→", "완성 아이템"));
        inv.setItem(45, button(Material.ARROW, ChatColor.YELLOW + "목록으로", "제작 목록으로 돌아갑니다."));
        inv.setItem(49, craftable
                ? button(Material.CRAFTING_TABLE, ChatColor.GREEN + "제작하기", "재료가 충분합니다. 클릭하여 1회 제작")
                : button(Material.BARRIER, ChatColor.RED + "재료 부족", "재료가 부족하여 제작할 수 없습니다."));
        inv.setItem(53, button(Material.BARRIER, ChatColor.RED + "닫기", "창 닫기"));
        player.openInventory(inv);
    }

    private List<Requirement> requirements(Recipe recipe) {
        List<Requirement> out = new ArrayList<>();
        if (recipe instanceof ShapedRecipe shaped) {
            Map<Character, Integer> counts = new LinkedHashMap<>();
            for (String row : shaped.getShape()) for (char c : row.toCharArray())
                if (c != ' ') counts.merge(c, 1, Integer::sum);
            for (var e : counts.entrySet()) {
                RecipeChoice choice = shaped.getChoiceMap().get(e.getKey());
                if (choice != null) out.add(new Requirement(choice, e.getValue()));
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            for (RecipeChoice choice : shapeless.getChoiceList()) if (choice != null) out.add(new Requirement(choice, 1));
        }
        return out;
    }

    private boolean canCraft(Player player, Recipe recipe) {
        ItemStack[] simulated = cloneItems(player.getInventory().getStorageContents());
        return consume(simulated, requirements(recipe));
    }

    private void craftOne(Player player, Recipe recipe, int page, List<Recipe> returnRecipes) {
        List<Requirement> reqs = requirements(recipe);
        ItemStack[] simulated = cloneItems(player.getInventory().getStorageContents());
        if (!consume(simulated, reqs)) {
            player.sendMessage(ChatColor.RED + "재료가 부족합니다. 상세 창에서 필요한 재료와 수량을 확인하세요.");
            return;
        }
        ItemStack output = recipe.getResult().clone();
        if (!insert(simulated, output.clone())) {
            player.sendMessage(ChatColor.RED + "인벤토리 공간이 부족합니다. 빈 공간을 만든 뒤 다시 시도하세요.");
            return;
        }
        player.getInventory().setStorageContents(simulated);
        player.sendMessage(ChatColor.GREEN + itemName(output.getType()) + " " + output.getAmount() + "개를 제작했습니다.");
        openDetails(player, recipe, page, recipes);
    }

    private boolean consume(ItemStack[] items, List<Requirement> reqs) {
        for (Requirement req : reqs) {
            int left = req.amount;
            for (int i = 0; i < items.length && left > 0; i++) {
                ItemStack stack = items[i];
                if (stack == null || stack.getType().isAir() || !req.choice.test(stack)) continue;
                int take = Math.min(left, stack.getAmount());
                stack.setAmount(stack.getAmount() - take);
                left -= take;
                if (stack.getAmount() <= 0) items[i] = null;
            }
            if (left > 0) return false;
        }
        return true;
    }

    private boolean insert(ItemStack[] items, ItemStack item) {
        int left = item.getAmount();
        for (ItemStack stack : items) {
            if (stack != null && stack.isSimilar(item) && stack.getAmount() < stack.getMaxStackSize()) {
                int n = Math.min(left, stack.getMaxStackSize() - stack.getAmount());
                stack.setAmount(stack.getAmount() + n);
                left -= n;
                if (left == 0) return true;
            }
        }
        for (int i = 0; i < items.length && left > 0; i++) {
            if (items[i] == null || items[i].getType().isAir()) {
                int n = Math.min(left, item.getMaxStackSize());
                items[i] = item.clone();
                items[i].setAmount(n);
                left -= n;
            }
        }
        return left == 0;
    }

    private ItemStack[] cloneItems(ItemStack[] src) {
        ItemStack[] copy = new ItemStack[src.length];
        for (int i = 0; i < src.length; i++) copy[i] = src[i] == null ? null : src[i].clone();
        return copy;
    }

    private ItemStack representative(RecipeChoice choice) {
        try { return choice.getItemStack().clone(); }
        catch (Exception ex) { return null; }
    }
    private String choiceName(RecipeChoice choice) {
        ItemStack item = representative(choice);
        return item == null ? "재료" : itemName(item.getType());
    }
    private Component translatedName(Material material) {
        String korean = koreanNames.get(material);
        return korean != null ? Component.text(korean)
                : Component.translatable("item.minecraft." + material.getKey().getKey());
    }

    private String itemName(Material material) {
        String n = koreanNames.get(material);
        if (n != null) return n;
        return material.name().toLowerCase(Locale.ROOT).replace('_', ' ');
    }
    private String normalize(String s) {
        return s.toLowerCase(Locale.ROOT).replace(" ", "").replace("_", "").replace("-", "");
    }
    private ItemStack button(Material type, String name, String lore) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) { meta.setDisplayName(name); meta.setLore(List.of(ChatColor.GRAY + lore)); item.setItemMeta(meta); }
        return item;
    }

    @EventHandler public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (holder.type == MenuType.LIST) {
            List<Recipe> shown = holder.recipes == null ? recipes : holder.recipes;
            if (slot >= 0 && slot < PAGE_SIZE) {
                int index = holder.page * PAGE_SIZE + slot;
                if (index < shown.size()) openDetails(player, shown.get(index), holder.page, shown);
            } else if (slot == 45 && holder.page > 0) openList(player, holder.page - 1, shown);
            else if (slot == 48) {
                awaitingSearch.add(player.getUniqueId());
                player.closeInventory();
                player.sendMessage(ChatColor.AQUA + "검색할 아이템 이름을 채팅에 입력하세요. '취소'를 입력하면 취소됩니다.");
            } else if (slot == 50) player.closeInventory();
            else if (slot == 53 && (holder.page + 1) * PAGE_SIZE < shown.size()) openList(player, holder.page + 1, shown);
        } else {
            if (slot == 45) openList(player, holder.page, holder.recipes == null ? recipes : holder.recipes);
            else if (slot == 49 && holder.recipe != null) {
                if (canCraft(player, holder.recipe)) craftOne(player, holder.recipe, holder.page, holder.recipes == null ? recipes : holder.recipes);
                else {
                    player.sendMessage(ChatColor.RED + "재료가 부족하여 제작할 수 없습니다.");
                    openDetails(player, holder.recipe, holder.page, holder.recipes == null ? recipes : holder.recipes);
                }
            } else if (slot == 53) player.closeInventory();
        }
    }

    @EventHandler public void onSearchChat(AsyncPlayerChatEvent event) {
        Player player = event.getPlayer();
        if (!awaitingSearch.remove(player.getUniqueId())) return;
        event.setCancelled(true);
        String query = event.getMessage().trim();
        Bukkit.getScheduler().runTask(this, () -> {
            if (!player.isOnline()) return;
            if (query.equalsIgnoreCase("취소")) {
                player.sendMessage(ChatColor.YELLOW + "아이템 검색을 취소했습니다.");
                openList(player, 0);
                return;
            }
            if (query.equalsIgnoreCase("전체")) {
                openList(player, 0);
                return;
            }
            String normalized = normalize(query);
            List<Recipe> found = recipes.stream()
                    .filter(r -> normalize(itemName(r.getResult().getType())).contains(normalized)
                            || normalize(r.getResult().getType().name()).contains(normalized))
                    .toList();
            if (found.isEmpty()) {
                player.sendMessage(ChatColor.RED + "검색 결과가 없습니다: " + query);
                openList(player, 0);
            } else {
                player.sendMessage(ChatColor.GREEN + "'" + query + "' 검색 결과: " + found.size() + "개");
                openList(player, 0, found);
            }
        });
    }

    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof MenuHolder) event.setCancelled(true);
    }

    private enum MenuType { LIST, DETAIL }
    private static final class MenuHolder implements InventoryHolder {
        final MenuType type; final int page; final Recipe recipe; List<Recipe> recipes; Inventory inventory;
        MenuHolder(MenuType type, int page, Recipe recipe) { this.type = type; this.page = page; this.recipe = recipe; }
        @Override public Inventory getInventory() { return inventory; }
    }
    private record Requirement(RecipeChoice choice, int amount) {}
}
