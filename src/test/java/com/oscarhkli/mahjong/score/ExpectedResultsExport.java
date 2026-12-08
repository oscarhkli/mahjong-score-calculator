package com.oscarhkli.mahjong.score;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.oscarhkli.mahjong.score.api.WinningHandRequest;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;

class ExpectedResultsExport {

  private static final Set<WinningHandType> LIMIT_HAND_EXTRAS =
      EnumSet.of(
          WinningHandType.PREVAILING_WIND,
          WinningHandType.SEAT_WIND,
          WinningHandType.ONE_DRAGON,
          WinningHandType.NO_FLOWERS,
          WinningHandType.FLOWER_OF_OWN_WIND,
          WinningHandType.ALL_FLOWERS,
          WinningHandType.FLOWER_HANDS,
          WinningHandType.GREAT_FLOWERS);
  private static final Set<WinningHandType> UNSPLITTABLE =
      EnumSet.of(
          WinningHandType.NINE_GATES, WinningHandType.THIRTEEN_ORPHANS, WinningHandType.ALL_KONGS);
  private static final List<MahjongSetType> SUITS =
      List.of(MahjongSetType.CHARACTER, MahjongSetType.BAMBOO, MahjongSetType.DOT);
  private static final Comparator<MahjongTileType> BY_INDEX =
      Comparator.comparingInt(MahjongTileType::getIndex);

  private final ObjectMapper mapper = new ObjectMapper();
  private final MeldsFactory meldsFactory = new MeldsFactory();
  private final BonusWinningConditionCalculator bonusCalculator =
      new BonusWinningConditionCalculator();
  private final ScoreCalculator calculator =
      new ScoreCalculator(meldsFactory, bonusCalculator, new WinningConditionCalculator());
  private Method deduceWinningHand;

  private record Split(List<MahjongTileType> chows, List<MahjongTileType> pongs, MahjongTileType eye) {}

  @Test
  void export() throws Exception {
    deduceWinningHand =
        ScoreCalculator.class.getDeclaredMethod(
            "deduceWinningHand", Melds.class, Melds.class, List.class, List.class, List.class);
    deduceWinningHand.setAccessible(true);

    var hands = mapper.createArrayNode();
    var n = 0;
    for (var row : providerRows(ScoreCalculatorTest.class, "deduceWinningHands")) {
      var request = mapper.createObjectNode();
      request.set("handTiles", mapper.valueToTree(row[0]));
      request.set("exposedMelds", exposedNode(row[1], row[2], row[3]));
      request.putArray("bonusTiles");
      request.putObject("wind").put("prevailing", "EAST").put("seat", "EAST");
      request
          .putObject("winningConditions")
          .put("isSelfPick", false)
          .put("isWinByLastCatch", false)
          .put("isRobbingKong", false)
          .put("isWinByKong", false)
          .put("isWinByDoubleKong", false);
      hands.add(exportHand("ScoreCalculatorTest#" + ++n, request));
    }
    var starting = mapper.readTree(getClass().getResourceAsStream("/starting-hands.json"));
    for (var entry : starting) {
      hands.add(exportHand(entry.get("source").asText(), entry.get("request")));
    }

    var groupings = mapper.createArrayNode();
    n = 0;
    for (var row : providerRows(MeldsFactoryTest.class, "constructMelds")) {
      var setType = (MahjongSetType) row[0];
      var tiles = (List<?>) row[1];
      var counts = new int[MahjongConstant.MAHJONG_TYPES];
      tiles.forEach(tile -> counts[((MahjongTileType) tile).getIndex()]++);
      var entry = groupings.addObject().put("source", "MeldsFactoryTest#" + ++n);
      entry.set("setType", mapper.valueToTree(setType));
      entry.set("tiles", mapper.valueToTree(tiles));
      entry.set("exposedMelds", exposedNode(row[2], row[3], row[4]));
      entry.set(
          "candidates",
          candidatesNode(meldsFactory.construct(setType, counts, exposed(row[2], row[3], row[4]))));
    }

    var patterns = mapper.createArrayNode();
    for (var type : WinningHandType.values()) {
      patterns
          .addObject()
          .put("type", type.name())
          .put("name", type.getWinningHandName())
          .put("faans", type.getScore())
          .put("limitHand", type.isLimitHand());
    }

    var dir = Files.createDirectories(Path.of("target/expected-results"));
    var writer = mapper.writerWithDefaultPrettyPrinter();
    writer.writeValue(dir.resolve("hands.json").toFile(), hands);
    writer.writeValue(dir.resolve("groupings.json").toFile(), groupings);
    writer.writeValue(dir.resolve("patterns.json").toFile(), patterns);
  }

  @SuppressWarnings("unchecked")
  private static List<Object[]> providerRows(Class<?> testClass, String provider)
      throws Exception {
    var method = testClass.getDeclaredMethod(provider);
    method.setAccessible(true);
    return ((Stream<Arguments>) method.invoke(null)).map(Arguments::get).toList();
  }

  @SuppressWarnings("unchecked")
  private static ExposedMelds exposed(Object chows, Object pongs, Object kongs) {
    return new ExposedMelds(
        (List<MahjongTileType>) chows,
        (List<MahjongTileType>) pongs,
        (List<MahjongTileType>) kongs);
  }

  private ObjectNode exposedNode(Object chows, Object pongs, Object kongs) {
    return mapper.valueToTree(exposed(chows, pongs, kongs));
  }

  private ObjectNode exportHand(String source, JsonNode requestNode) throws Exception {
    var request = mapper.treeToValue(requestNode, WinningHandRequest.class);
    var exposedMelds = Optional.ofNullable(request.exposedMelds()).orElseGet(ExposedMelds::new);
    var conditions =
        Optional.ofNullable(request.winningConditions()).orElseGet(WinningConditions::new);
    checkScreenLimits(source, request, exposedMelds, conditions);

    var entry = mapper.createObjectNode().put("source", source);
    entry.set("request", requestNode);
    List<WinningHandType> java = null;
    try {
      java =
          calculator
              .calculate(
                  request.handTiles(),
                  exposedMelds,
                  request.bonusTiles(),
                  request.wind(),
                  conditions)
              .getWinningHandTypes();
    } catch (NullPointerException e) {
      entry.putObject("java").put("error", "NullPointerException");
    }
    var counts = calculator.constructMahjongTiles(request.handTiles());
    if (java != null) {
      var groupings = entry.putObject("groupings");
      Stream.concat(Stream.of(MahjongSetType.WIND, MahjongSetType.DRAGON), SUITS.stream())
          .forEach(
              setType ->
                  groupings.set(
                      setType.name(),
                      candidatesNode(meldsFactory.construct(setType, counts, exposedMelds))));
      entry.set("java", resultNode(java));
    }

    var combinations = combinations(counts, exposedMelds, request, conditions);
    if (java != null && !java.contains(WinningHandType.TRICK_HAND)) {
      var javaFaans = faans(java);
      if (combinations.stream().anyMatch(c -> faans(c) > javaFaans)) {
        throw new AssertionError(source + ": a split outscores Java");
      }
      if (java.stream().noneMatch(UNSPLITTABLE::contains)
          && !combinations.isEmpty()
          && combinations.stream().noneMatch(c -> faans(c) == javaFaans)) {
        throw new AssertionError(source + ": no split matches Java");
      }
    }

    var candidates = new ArrayList<List<WinningHandType>>();
    if (java != null) {
      candidates.add(java);
    }
    candidates.addAll(combinations);
    var best =
        candidates.stream()
            .reduce((a, b) -> faans(b) > faans(a) ? b : a)
            .orElseThrow(() -> new AssertionError(source + ": no result"));
    var expected = new ArrayList<>(best);
    var removed =
        expected.stream().anyMatch(WinningHandType::isLimitHand)
            && expected.removeIf(LIMIT_HAND_EXTRAS::contains);
    entry.set("expected", resultNode(expected));

    var reasons = entry.putArray("reasons");
    if (java == null) {
      reasons.add("null eye");
    } else if (java.equals(List.of(WinningHandType.TRICK_HAND))
        && !expected.equals(List.of(WinningHandType.TRICK_HAND))) {
      reasons.add("missed grouping");
    }
    if (removed) {
      reasons.add("limit hand extras");
    }
    if (reasons.isEmpty()) {
      entry.remove("reasons");
      if (!expected.equals(java)) {
        throw new AssertionError(source + ": expected differs from Java with no reason");
      }
    }
    return entry;
  }

  private static void checkScreenLimits(
      String source,
      WinningHandRequest request,
      ExposedMelds exposedMelds,
      WinningConditions conditions) {
    var counts = new int[MahjongConstant.MAHJONG_TYPES];
    request.handTiles().forEach(tile -> counts[tile.getIndex()]++);
    exposedMelds.getChows().forEach(tile -> {
      for (var i = 0; i < 3; i++) {
        counts[tile.getIndex() + i]++;
      }
    });
    exposedMelds.getPongs().forEach(tile -> counts[tile.getIndex()] += 3);
    exposedMelds.getKongs().forEach(tile -> counts[tile.getIndex()] += 4);
    var melds =
        exposedMelds.getChows().size()
            + exposedMelds.getPongs().size()
            + exposedMelds.getKongs().size();
    var kongs = exposedMelds.getKongs().size();
    var afterSelfPick =
        Stream.of(
                conditions.isWinByLastCatch(),
                conditions.isWinByKong(),
                conditions.isWinByDoubleKong())
            .filter(b -> b)
            .count();
    var broken =
        request.wind() == null
            || request.wind().prevailing() == null
            || request.wind().seat() == null
            || Arrays.stream(counts).anyMatch(c -> c > 4)
            || request.bonusTiles().size() < 7 && request.handTiles().size() + 3 * melds != 14
            || conditions.isWinByKong() && kongs < 1
            || conditions.isWinByDoubleKong() && kongs < 2
            || afterSelfPick > 1
            || afterSelfPick == 1 && !conditions.isSelfPick()
            || conditions.isSelfPick() && conditions.isRobbingKong();
    if (broken) {
      throw new AssertionError(source + ": the screen cannot send this hand");
    }
  }

  private List<List<WinningHandType>> combinations(
      int[] counts,
      ExposedMelds exposedMelds,
      WinningHandRequest request,
      WinningConditions conditions)
      throws Exception {
    var wind = meldsFactory.construct(MahjongSetType.WIND, counts, exposedMelds).getFirst();
    var dragon = meldsFactory.construct(MahjongSetType.DRAGON, counts, exposedMelds).getFirst();
    var results = new ArrayList<List<WinningHandType>>();
    if (wind.getUnusedTileCount() > 0 || dragon.getUnusedTileCount() > 0) {
      return results;
    }
    var honourEyes = (wind.hasEyes() ? 1 : 0) + (dragon.hasEyes() ? 1 : 0);
    var splits = SUITS.stream().map(suit -> splits(suit, counts)).toList();
    var bonusHands =
        bonusCalculator.calculateBonusWinningHands(
            wind, dragon, request.bonusTiles(), request.wind(), exposedMelds);
    for (var character : splits.get(0)) {
      for (var bamboo : splits.get(1)) {
        for (var dot : splits.get(2)) {
          var combination = List.of(character, bamboo, dot);
          if (honourEyes + combination.stream().filter(s -> s.eye() != null).count() != 1) {
            continue;
          }
          var melds = new ArrayList<Melds>();
          for (var i = 0; i < 3; i++) {
            melds.add(suitMelds(SUITS.get(i), combination.get(i), exposedMelds));
          }
          @SuppressWarnings("unchecked")
          var hand =
              (List<WinningHandType>)
                  deduceWinningHand.invoke(
                      calculator,
                      wind,
                      dragon,
                      List.of(melds.get(0)),
                      List.of(melds.get(1)),
                      List.of(melds.get(2)));
          results.add(
              calculator.constructFinalWinningHands(
                  conditions, exposedMelds, new ArrayList<>(hand), bonusHands));
        }
      }
    }
    return results;
  }

  private static Melds suitMelds(MahjongSetType suit, Split split, ExposedMelds exposedMelds) {
    var suitExposed = new ExposedMelds(exposedMelds, suit);
    var chows = new ArrayList<>(split.chows());
    chows.addAll(suitExposed.getChows());
    chows.sort(BY_INDEX);
    var pongs = new ArrayList<>(split.pongs());
    pongs.addAll(suitExposed.getPongs());
    pongs.sort(BY_INDEX);
    return new Melds(
        suit, chows, pongs, suitExposed.getKongs(), split.eye(), new int[10], 0, 0);
  }

  private static List<Split> splits(MahjongSetType suit, int[] counts) {
    var start = suit.getStartingTile().getIndex();
    var suitCounts = Arrays.copyOfRange(counts, start, start + 9);
    var results = new ArrayList<Split>();
    search(suitCounts, start, new ArrayList<>(), new ArrayList<>(), null, results);
    return results;
  }

  private static void search(
      int[] counts,
      int start,
      List<MahjongTileType> chows,
      List<MahjongTileType> pongs,
      MahjongTileType eye,
      List<Split> results) {
    var i = 0;
    while (i < 9 && counts[i] == 0) {
      i++;
    }
    if (i == 9) {
      results.add(new Split(List.copyOf(chows), List.copyOf(pongs), eye));
      return;
    }
    var tile = MahjongTileType.valueOfIndex(start + i);
    if (counts[i] >= 3) {
      counts[i] -= 3;
      pongs.add(tile);
      search(counts, start, chows, pongs, eye, results);
      pongs.removeLast();
      counts[i] += 3;
    }
    if (eye == null && counts[i] >= 2) {
      counts[i] -= 2;
      search(counts, start, chows, pongs, tile, results);
      counts[i] += 2;
    }
    if (i < 7 && counts[i + 1] > 0 && counts[i + 2] > 0) {
      counts[i]--;
      counts[i + 1]--;
      counts[i + 2]--;
      chows.add(tile);
      search(counts, start, chows, pongs, eye, results);
      chows.removeLast();
      counts[i]++;
      counts[i + 1]++;
      counts[i + 2]++;
    }
  }

  private static int faans(List<WinningHandType> types) {
    return new WinningHand(types).getFaans();
  }

  private ObjectNode resultNode(List<WinningHandType> types) {
    var node = mapper.createObjectNode();
    node.set("winningHandTypes", mapper.valueToTree(types));
    return node.put("faans", faans(types));
  }

  private ArrayNode candidatesNode(List<Melds> candidates) {
    var nodes = mapper.createArrayNode();
    for (var melds : candidates) {
      var node = nodes.addObject();
      node.set("chows", mapper.valueToTree(melds.getChows()));
      node.set("pongs", mapper.valueToTree(melds.getPongs()));
      node.set("kongs", mapper.valueToTree(melds.getKongs()));
      node.set("eye", mapper.valueToTree(melds.getEye()));
      var unused = node.putArray("unused");
      var start = melds.getMahjongSetType().getStartingTile().getIndex();
      var unusedTiles = melds.getUnusedTiles();
      for (var i = 1; i < unusedTiles.length; i++) {
        for (var k = 0; k < unusedTiles[i]; k++) {
          unused.add(MahjongTileType.valueOfIndex(start - 1 + i).name());
        }
      }
    }
    return nodes;
  }
}
