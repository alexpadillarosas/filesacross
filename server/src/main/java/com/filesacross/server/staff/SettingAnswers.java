package com.filesacross.server.staff;

import com.filesacross.core.history.SettingChange;
import com.filesacross.core.settings.Running;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingChanges;
import com.filesacross.core.settings.SettingGroup;
import com.filesacross.core.settings.SettingResult;
import com.filesacross.core.settings.SettingSource;
import com.filesacross.core.settings.ShownSetting;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** What both pages with settings send and get: the one of the Super Admin and of a practice. */
final class SettingAnswers {

  private static final String ABOUT = "about:blank";

  /** What a value counts. */
  public enum SettingUnit {
    COUNT,
    MEGABYTES,
    CHOICE,
    SECONDS,
    MINUTES,
    HOURS,
    DAYS,
    MONTHS;

    static SettingUnit of(Setting.Type type) {
      return switch (type) {
        case COUNT -> COUNT;
        case MEGABYTES -> MEGABYTES;
        case CHOICE -> CHOICE;
        case SECONDS -> SECONDS;
        case MINUTES -> MINUTES;
        case HOURS -> HOURS;
        case DAYS -> DAYS;
        case MONTHS -> MONTHS;
      };
    }
  }

  /**
   * @param value what counts now
   * @param standard what counts after "Use the standard value", and standardSource where that comes
   *     from
   * @param lowest with highest the range. Only a release changes it
   * @param ofPractices whether a practice can choose its own value
   * @param running what a new value does with what runs already
   * @param openWork whether whoever asks can choose that a new value counts for open Requests, too
   */
  @Schema(
      name = "SettingNow",
      requiredProperties = {
        "setting",
        "group",
        "unit",
        "value",
        "source",
        "standard",
        "standardSource",
        "lowest",
        "highest",
        "ofPractices",
        "running",
        "openWork"
      })
  public record SettingAnswer(
      Setting setting,
      SettingGroup group,
      SettingUnit unit,
      int value,
      SettingSource source,
      int standard,
      SettingSource standardSource,
      int lowest,
      int highest,
      boolean ofPractices,
      Running running,
      boolean openWork) {

    /**
     * @param isHelping whether FilesAcross acts in the practice, and so never changes its Requests
     */
    static SettingAnswer of(ShownSetting shown, boolean isHelping) {
      var setting = shown.setting();
      return new SettingAnswer(
          setting,
          SettingGroup.of(setting),
          SettingUnit.of(setting.type()),
          shown.value(),
          shown.source(),
          shown.standard(),
          shown.standardSource(),
          setting.lowest(),
          setting.highest(),
          setting.changedBy() == Setting.ChangedBy.PRACTICE_ADMIN,
          Running.of(setting),
          !isHelping && Running.canCountForOpenWork(setting));
    }
  }

  /** Every setting that whoever asks can see. */
  @Schema(
      name = "Settings",
      requiredProperties = {"settings"})
  public record AllAnswer(List<SettingAnswer> settings) {

    static AllAnswer of(List<ShownSetting> shown, boolean isHelping) {
      return new AllAnswer(shown.stream().map(one -> SettingAnswer.of(one, isHelping)).toList());
    }
  }

  /**
   * @param value the wanted one. Missing for the standard one
   * @param standard whether the standard value is wanted
   * @param seenValue with seenSource what the page showed, so that nothing newer is overwritten
   * @param seenStandard the standard value that the page showed. Only when that is wanted
   * @param openWork whether the new value counts for open Requests, too
   * @param pressedBy the email of whoever pressed, as the session said it. An old page can belong
   *     to somebody else
   */
  @Schema(requiredProperties = {"setting", "seenValue", "seenSource", "pressedBy"})
  public record SettingRequest(
      Setting setting,
      Integer value,
      Boolean standard,
      Integer seenValue,
      SettingSource seenSource,
      Integer seenStandard,
      Boolean openWork,
      String pressedBy) {

    SettingChanges.Wanted wanted() {
      if ((value == null) != Boolean.TRUE.equals(standard)
          || (value == null) != (seenStandard != null)) {
        throw new ProblemException(ProblemCode.BAD_REQUEST);
      }
      return new SettingChanges.Wanted(
          ProblemException.unlessPresent(setting),
          value,
          ProblemException.unlessPresent(seenValue),
          ProblemException.unlessPresent(seenSource),
          seenStandard == null ? 0 : seenStandard,
          Boolean.TRUE.equals(openWork));
    }
  }

  /**
   * @param everywhere whether it counts for everything that runs. Otherwise the server goes on with
   *     that by itself
   */
  @Schema(requiredProperties = {"now", "everywhere"})
  public record SavedSetting(SettingAnswer now, boolean everywhere) {}

  @Schema(requiredProperties = {"setting"})
  public record SettingHistoryRequest(Setting setting) {}

  @Schema(requiredProperties = {"setting"})
  public record OpenWorkRequest(Setting setting) {}

  /**
   * @param count how many open Requests a new value would count for now. Missing when they couldn't
   *     be counted in time
   */
  public record OpenWorkCount(Integer count) {}

  /**
   * @param by the name of whoever did it, or the email of somebody without one. Missing when nobody
   *     is known
   * @param support whether it was FilesAcross, who acted in the practice
   * @param openWork whether it counted for open Requests, too
   */
  @Schema(
      name = "SettingChange",
      requiredProperties = {"id", "at", "support", "oldValue", "newValue", "openWork"})
  public record ChangeAnswer(
      UUID id,
      Instant at,
      String by,
      boolean support,
      int oldValue,
      int newValue,
      SettingSource oldSource,
      SettingSource newSource,
      boolean openWork) {

    static ChangeAnswer of(SettingChange change) {
      return new ChangeAnswer(
          change.id(),
          change.at(),
          change.by(),
          change.isSupport(),
          change.oldValue(),
          change.newValue(),
          sourceOf(change.oldSource()),
          sourceOf(change.newSource()),
          change.openWork());
    }

    /** Null for one that only a later release knows. */
    private static SettingSource sourceOf(String name) {
      return Arrays.stream(SettingSource.values())
          .filter(source -> source.name().equals(name))
          .findFirst()
          .orElse(null);
    }
  }

  /**
   * @param changes the newest first, at most 50
   * @param more whether there are older ones, which stay stored
   */
  @Schema(requiredProperties = {"changes", "more"})
  public record SettingHistory(List<ChangeAnswer> changes, boolean more) {

    static SettingHistory of(SettingChanges.Earlier earlier) {
      return new SettingHistory(
          earlier.changes().stream().map(ChangeAnswer::of).toList(), earlier.isMoreLeft());
    }
  }

  /** A {@link Problem} that says which values are possible. */
  @Schema(requiredProperties = {"type", "status", "code", "lowest", "highest"})
  public record SettingRangeProblem(
      String type, int status, String code, int lowest, int highest) {}

  /** A {@link Problem} that names the other setting, and which values fit it. */
  @Schema(
      requiredProperties = {"type", "status", "code", "other", "otherValue", "lowest", "highest"})
  public record SettingContradictsProblem(
      String type,
      int status,
      String code,
      Setting other,
      int otherValue,
      int lowest,
      int highest) {}

  /** A {@link Problem} that says when the next change is possible. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record SettingLimitProblem(String type, int status, String code, Instant nextAt) {}

  private SettingAnswers() {}

  static Response answer(SettingResult result, boolean isHelping) {
    return switch (result) {
      case SettingResult.Saved(var now, var isFinished) ->
          Response.ok(new SavedSetting(SettingAnswer.of(now, isHelping), isFinished)).build();
      case SettingResult.NotPossible() -> throw new ProblemException(ProblemCode.BAD_REQUEST);
      case SettingResult.OutOfRange(var lowest, var highest) -> {
        var problem = ProblemCode.SETTING_OUT_OF_RANGE;
        yield problem(
            problem,
            new SettingRangeProblem(ABOUT, problem.status(), problem.code(), lowest, highest));
      }
      case SettingResult.Contradicts(var other, var otherValue, var lowest, var highest) -> {
        var problem = ProblemCode.SETTING_CONTRADICTS;
        yield problem(
            problem,
            new SettingContradictsProblem(
                ABOUT, problem.status(), problem.code(), other, otherValue, lowest, highest));
      }
      case SettingResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.SETTING_CHANGED);
      case SettingResult.Limit(var nextAt) -> {
        var problem = ProblemCode.SETTING_LIMIT;
        yield problem(
            problem, new SettingLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
    };
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }
}
