package com.emailawesome.sdk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import com.emailawesome.sdk.StubServer.Reply;
import com.emailawesome.sdk.errors.ApiException;
import com.emailawesome.sdk.errors.ConnectionException;
import com.emailawesome.sdk.errors.ServerException;
import com.emailawesome.sdk.errors.TimeoutException;
import com.emailawesome.sdk.internal.Models;
import com.emailawesome.sdk.model.AccountStatus;
import com.emailawesome.sdk.model.BulkValidationResult;
import com.emailawesome.sdk.model.ListExport;
import com.emailawesome.sdk.model.MxRecord;
import com.emailawesome.sdk.model.RealtimeMode;
import com.emailawesome.sdk.model.RealtimeResult;
import com.emailawesome.sdk.model.Validation;
import com.emailawesome.sdk.model.ValidationList;
import com.emailawesome.sdk.model.ValidationListDetails;
import com.emailawesome.sdk.model.ValidationStatus;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Result-model behaviour. Some cases reach the model through reflection so that each fails
 * on its own instead of the whole test tree failing to compile. The model surface covered:
 *
 * <pre>
 * RealtimeResult#getDeliverable() : Boolean        // wire value, null when absent, never computed
 * RealtimeResult#getRiskLevel()   : RiskLevel      // open value, unknown values kept raw
 * com.emailawesome.sdk.model.RiskLevel             // public final; static of(String); raw(); LOW, HIGH
 * MxRecord#getPriority() : Integer, #getExchange() : String   // wire values, never copied from pref/hostname
 * ValidationListDetails.ValidationMetrics#getTotal() : Integer // wire value, null when absent
 * ValidationList#getStatus(), ValidationListDetails#getStatus() : ValidationStatus
 *                                                  // both list and details use the open value
 *                                                  // class; unknown values stay raw
 * Validation#freeze deep: Set and array values become unmodifiable Lists
 * AccountStatus#toString shows no balance
 * </pre>
 */
class ResultModelsTest {

  private static final String EMAIL = "jane.secret@example.com";

  private static Object call(Object target, String method) {
    final Method m;
    try {
      m = target.getClass().getMethod(method);
    } catch (NoSuchMethodException e) {
      return fail(target.getClass().getSimpleName() + " has no public " + method + "()");
    }
    try {
      return m.invoke(target);
    } catch (IllegalAccessException | InvocationTargetException e) {
      return fail(method + " failed: " + e);
    }
  }

  private static Map<String, Object> map(Object... kv) {
    final Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  private static RealtimeResult realtime(Object... kv) {
    return Models.realtime(map(kv));
  }

  // ---- (1) realtime fields -------------------------------------------------------------------

  @Test
  void realtimeDeliverableIsReadFromTheWireNotComputedFromStatus() {
    assertThat(call(realtime("status", "VALID", "deliverable", false), "getDeliverable"))
        .isEqualTo(Boolean.FALSE);
    assertThat(call(realtime("status", "COMPLETE", "deliverable", true), "getDeliverable"))
        .isEqualTo(Boolean.TRUE);
  }

  @Test
  void realtimeDeliverableIsNullWhenAbsentEvenIfStatusIsValid() {
    assertThat(call(realtime("status", "VALID"), "getDeliverable")).isNull();
  }

  @Test
  void realtimeRiskLevelIsAnOpenValueKeepingUnknownValuesRawWithCasePreserved() {
    final Object known = call(realtime("risk_level", "LOW"), "getRiskLevel");
    final Object unknown = call(realtime("risk_level", "Medium-Rare"), "getRiskLevel");
    assertThat(known).isNotNull();
    assertThat(unknown).isNotNull();
    assertThat(known).isNotInstanceOf(String.class);
    assertThat(call(known, "raw")).isEqualTo("LOW");
    assertThat(call(unknown, "raw")).isEqualTo("Medium-Rare");
    assertThat(unknown.toString()).isEqualTo("Medium-Rare");
    assertThat(unknown).isEqualTo(call(realtime("risk_level", "Medium-Rare"), "getRiskLevel"));
    assertThat(unknown).isNotEqualTo(call(realtime("risk_level", "medium-rare"), "getRiskLevel"));
  }

  @Test
  void realtimeRiskLevelKnownConstantsAreInterned() throws Exception {
    final Class<?> type;
    try {
      type = Class.forName("com.emailawesome.sdk.model.RiskLevel");
    } catch (ClassNotFoundException e) {
      fail("com.emailawesome.sdk.model.RiskLevel does not exist");
      return;
    }
    final Object low = type.getField("LOW").get(null);
    assertThat(call(realtime("risk_level", "LOW"), "getRiskLevel")).isSameAs(low);
    assertThat(call(realtime("risk_level", "HIGH"), "getRiskLevel"))
        .isSameAs(type.getField("HIGH").get(null));
  }

  @Test
  void realtimeRiskLevelIsNullWhenAbsent() {
    assertThat(call(realtime("status", "VALID"), "getRiskLevel")).isNull();
  }

  @Test
  void mxRecordPriorityAndExchangeAreReadFromTheWire() {
    final RealtimeResult r =
        realtime(
            "mx_records",
            Arrays.asList(
                map("pref", 10, "hostname", "mx1.example.com", "priority", 5, "exchange", "other.example.com")));
    final MxRecord mx = r.getMxRecords().get(0);
    assertThat(call(mx, "getPriority")).isEqualTo(5);
    assertThat(call(mx, "getExchange")).isEqualTo("other.example.com");
    assertThat(mx.getPref()).isEqualTo(10);
    assertThat(mx.getHostname()).isEqualTo("mx1.example.com");
  }

  @Test
  void mxRecordPriorityAndExchangeAreNullWhenAbsentAndNotCopiedFromPrefAndHostname() {
    final RealtimeResult r =
        realtime("mx_records", Arrays.asList(map("pref", 10, "hostname", "mx1.example.com")));
    final MxRecord mx = r.getMxRecords().get(0);
    assertThat(call(mx, "getPriority")).isNull();
    assertThat(call(mx, "getExchange")).isNull();
  }

  @Test
  void validationMetricsTotalIsReadFromTheWireNotComputed() {
    final ValidationListDetails d =
        Models.listDetails(
            map(
                "validation_email_metrics",
                map("pending", 1, "completed", 2, "failed", 3, "in_progress", 4, "total", 99)));
    assertThat(call(d.getValidationEmailMetrics(), "getTotal")).isEqualTo(99);
  }

  @Test
  void validationMetricsTotalIsNullWhenAbsentEvenIfTheCountsArePresent() {
    final ValidationListDetails d =
        Models.listDetails(
            map("validation_email_metrics", map("pending", 1, "completed", 2, "failed", 3, "in_progress", 4)));
    assertThat(call(d.getValidationEmailMetrics(), "getTotal")).isNull();
  }

  // ---- guard: a missing count is null, never 0 ------------------------------------------

  @Test
  void d9MissingMetricCountsAreNullNotZero() {
    final ValidationListDetails d =
        Models.listDetails(
            map("email_metrics", map("valid_emails", 7), "validation_email_metrics", map("pending", 1)));
    assertThat(d.getEmailMetrics().getValidEmails()).isEqualTo(7);
    assertThat(d.getEmailMetrics().getInvalidEmails()).isNull();
    assertThat(d.getEmailMetrics().getUnknownEmails()).isNull();
    assertThat(d.getEmailMetrics().getCatchAllEmails()).isNull();
    assertThat(d.getEmailMetrics().getPendingEmails()).isNull();
    assertThat(d.getValidationEmailMetrics().getPending()).isEqualTo(1);
    assertThat(d.getValidationEmailMetrics().getCompleted()).isNull();
    assertThat(d.getValidationEmailMetrics().getFailed()).isNull();
    assertThat(d.getValidationEmailMetrics().getInProgress()).isNull();
  }

  @Test
  void d9AZeroCountStaysZero() {
    final ValidationListDetails d =
        Models.listDetails(map("email_metrics", map("valid_emails", 0)));
    assertThat(d.getEmailMetrics().getValidEmails()).isEqualTo(0);
  }

  // ---- list status type ------------------------------------------------------------------

  /** The contract uses EmailValidationStatus for both lists and details: both getters are typed. */
  @Test
  void d3ListAndDetailsStatusAreBothTheOpenValidationStatus() throws Exception {
    assertThat(ValidationList.class.getMethod("getStatus").getReturnType())
        .isEqualTo(ValidationStatus.class);
    assertThat(ValidationListDetails.class.getMethod("getStatus").getReturnType())
        .isEqualTo(ValidationStatus.class);
  }

  @Test
  void d3UnknownStatusStaysRawOnBothViaValidationStatusOf() {
    assertThat(call(Models.listDetails(map("status", "SOMETHING_NEW")), "getStatus"))
        .isEqualTo(ValidationStatus.of("SOMETHING_NEW"));
    assertThat(call(Models.validationList(map("status", "SOMETHING_NEW")), "getStatus"))
        .isEqualTo(ValidationStatus.of("SOMETHING_NEW"));
    assertThat(call(Models.validationList(map("status", "PENDING")), "getStatus"))
        .isSameAs(ValidationStatus.PENDING);
  }

  // ---- raw deeply immutable and not aliased ---------------------------------------------

  private static final List<Function<Map<String, Object>, Map<String, Object>>> RAWS =
      Arrays.asList(
          w -> Models.validation(w).raw(),
          w -> Models.validationList(w).raw(),
          w -> Models.listDetails(w).raw(),
          w -> Models.realtime(w).raw(),
          w -> Models.accountStatus(w).raw());

  @Test
  void d13SetValuesInRawBecomeUnmodifiableListsAndAreNotAliased() {
    for (final Function<Map<String, Object>, Map<String, Object>> raw : RAWS) {
      final Set<Object> source = new LinkedHashSet<>(Arrays.asList("a", "b"));
      final Map<String, Object> out = raw.apply(map("tags", source));
      assertThat(out.get("tags")).isInstanceOf(List.class);
      assertThat((List<Object>) out.get("tags")).containsExactly("a", "b");
      assertThatThrownBy(() -> ((List<Object>) out.get("tags")).add("c"))
          .isInstanceOf(UnsupportedOperationException.class);
      source.add("c");
      assertThat((List<Object>) out.get("tags")).containsExactly("a", "b");
    }
  }

  @Test
  void d13ArrayValuesInRawBecomeUnmodifiableListsAndAreNotAliased() {
    for (final Function<Map<String, Object>, Map<String, Object>> raw : RAWS) {
      final String[] source = {"a", "b"};
      final Map<String, Object> out = raw.apply(map("tags", source));
      assertThat(out.get("tags")).isInstanceOf(List.class);
      assertThat((List<Object>) out.get("tags")).containsExactly("a", "b");
      source[0] = "changed";
      assertThat((List<Object>) out.get("tags")).containsExactly("a", "b");
    }
  }

  @Test
  void d13SetsAndArraysNestedInsideListsAndMapsAreFrozenToo() {
    final Set<Object> inner = new LinkedHashSet<>(Arrays.asList(1, 2));
    final Map<String, Object> out =
        Models.validation(map("nested", Arrays.asList(map("deep", inner)))).raw();
    final Object deep = ((Map<?, ?>) ((List<?>) out.get("nested")).get(0)).get("deep");
    assertThat(deep).isInstanceOf(List.class);
    assertThatThrownBy(() -> ((List<Object>) deep).add(3))
        .isInstanceOf(UnsupportedOperationException.class);
    inner.add(3);
    assertThat((List<Object>) deep).containsExactly(1, 2);
  }

  @Test
  void d13MapsAndListsAreNotAliasedWithTheSourceAndAreUnmodifiable() {
    for (final Function<Map<String, Object>, Map<String, Object>> raw : RAWS) {
      final Map<String, Object> inner = map("k", "v");
      final List<Object> list = new ArrayList<>(Arrays.asList("x"));
      final Map<String, Object> source = map("obj", inner, "list", list);
      final Map<String, Object> out = raw.apply(source);
      inner.put("k", "changed");
      list.add("y");
      source.put("late", 1);
      assertThat(out).doesNotContainKey("late");
      assertThat(((Map<?, ?>) out.get("obj")).get("k")).isEqualTo("v");
      assertThat((List<Object>) out.get("list")).containsExactly("x");
      assertThatThrownBy(() -> ((Map<String, Object>) out.get("obj")).put("z", 1))
          .isInstanceOf(UnsupportedOperationException.class);
      assertThatThrownBy(() -> ((List<Object>) out.get("list")).add("z"))
          .isInstanceOf(UnsupportedOperationException.class);
    }
  }

  @Test
  void d13TypedAccessorsReferenceTheFrozenSubtreesNotLiveSourceData() {
    final Map<String, Object> topUp = map("enabled", true);
    final AccountStatus a = Models.accountStatus(map("top_up", topUp));
    topUp.put("enabled", false);
    assertThat(a.getTopUp()).containsEntry("enabled", true);
    assertThatThrownBy(() -> a.getTopUp().put("x", 1))
        .isInstanceOf(UnsupportedOperationException.class);
    final RealtimeResult r = realtime("ips", new ArrayList<>(Arrays.asList("1.1.1.1")));
    assertThatThrownBy(() -> r.getIps().add("2.2.2.2"))
        .isInstanceOf(UnsupportedOperationException.class);
  }

  // ---- toString shows ids, statuses and counts only -------------------------------------

  @Test
  void d14AccountStatusToStringShowsNoBalancePlanOrTopUp() {
    final AccountStatus a =
        Models.accountStatus(
            map(
                "balance", 987654,
                "subscription",
                    map("id", "sub_1", "plan", map("name", "Enterprise Gold"), "cancel_at_period_end", false),
                "top_up", map("amount", 424242)));
    final String s = a.toString();
    assertThat(s).doesNotContain("987654").doesNotContain("balance");
    assertThat(s).doesNotContain("Enterprise Gold").doesNotContain("424242");
    assertThat(s).doesNotContain("Enterprise").doesNotContain("plan");
  }

  @Test
  void d14SubscriptionToStringShowsNoPlan() {
    final String s =
        Models.accountStatus(map("subscription", map("id", "sub_1", "plan", map("name", "Enterprise Gold"))))
            .getSubscription()
            .toString();
    assertThat(s).doesNotContain("Enterprise Gold").doesNotContain("plan");
  }

  @Test
  void d14RealtimeResultToStringShowsNoAddressDomainMxOrIps() {
    final String s =
        realtime(
                "email_address", EMAIL,
                "status", "VALID",
                "domain", "example.com",
                "root_domain", "example.com",
                "inferred_email_provider", "google",
                "validator", "smtp",
                "mx_records", Arrays.asList(map("pref", 10, "hostname", "mx1.example.com")),
                "ips", Arrays.asList("1.2.3.4"))
            .toString();
    assertThat(s).contains("VALID");
    assertThat(s)
        .doesNotContain("jane")
        .doesNotContain("example.com")
        .doesNotContain("1.2.3.4")
        .doesNotContain("google");
  }

  @Test
  void d14ValidationAndListModelsShowNoEmailNameOrDownloadLink() {
    assertThat(
            Models.validation(map("id", "v-1", "status", "COMPLETE", "email_address", EMAIL)).toString())
        .contains("v-1")
        .contains("COMPLETE")
        .doesNotContain("jane");
    assertThat(
            Models.listExport(map("id", "e-1", "download_link", "https://dl.example.com/secret?sig=abc"))
                .toString())
        .contains("e-1")
        .doesNotContain("secret")
        .doesNotContain("dl.example.com");
    assertThat(
            Models.validationList(map("id", "l-1", "status", "PENDING", "name", "customers-2026.csv"))
                .toString())
        .contains("l-1")
        .doesNotContain("customers");
    assertThat(
            Models.listDetails(
                    map("id", "l-1", "status", "COMPLETE", "name", "customers-2026.csv"))
                .toString())
        .contains("l-1")
        .doesNotContain("customers");
  }

  @Test
  void d14BulkResultToStringShowsCountsOnly() {
    final String s =
        Models.bulk(
                map(
                    "accepted_validations",
                    Arrays.asList(map("id", "v-1", "status", "PENDING", "email_address", EMAIL)),
                    "rejected_validations",
                    Collections.emptyList()))
            .toString();
    assertThat(s).isEqualTo("BulkValidationResult{accepted=1, rejected=0}");
  }

  @Test
  void d14MxRecordToStringShowsNoHostnameOrExchange() {
    final RealtimeResult r =
        realtime(
            "mx_records",
            Arrays.asList(
                map("pref", 10, "hostname", "mx1.example.com", "priority", 5, "exchange", "ex.example.org")));
    final String s = r.getMxRecords().get(0).toString();
    assertThat(s).doesNotContain("mx1.example.com").doesNotContain("ex.example.org");
    assertThat(s).doesNotContain("example");
  }

  // ---- malformed new fields are malformed 2xx bodies (base ApiException) ---------------------

  private static final String[][] MALFORMED_REALTIME = {
    {"deliverable", "\"yes\""},
    {"risk_level", "5"},
    {"mx_records", "[{\"exchange\":5}]"},
    {"mx_records", "[{\"priority\":\"1\"}]"},
  };

  @ParameterizedTest
  @EnumSource(RealtimeMode.class)
  void malformedNewRealtimeFieldsRaiseTheBaseApiException(RealtimeMode mode) {
    for (final String[] bad : MALFORMED_REALTIME) {
      try (StubServer server = new StubServer();
          EmailAwesomeClient c = quietClient(server)) {
        server.fallback(Reply.json(200, "{\"status\":\"VALID\",\"" + bad[0] + "\":" + bad[1] + "}"));
        assertBaseApiException(() -> c.realtime().validate(EMAIL, mode), 200, bad[0] + "=" + bad[1]);
        assertThat(server.requestCount()).isEqualTo(1);
      }
    }
  }

  @Test
  void malformedValidationMetricsTotalRaisesTheBaseApiException() {
    try (StubServer server = new StubServer();
        EmailAwesomeClient c = quietClient(server)) {
      server.fallback(
          Reply.json(200, "{\"id\":\"l-1\",\"validation_email_metrics\":{\"total\":\"9\"}}"));
      assertBaseApiException(() -> c.lists().get("l-1"), 200, "total");
    }
  }

  private static void assertBaseApiException(
      org.assertj.core.api.ThrowableAssert.ThrowingCallable call, int status, String what) {
    assertThatThrownBy(call)
        .as(what)
        .isInstanceOf(ApiException.class)
        .satisfies(
            t -> {
              assertThat(t.getClass()).isEqualTo(ApiException.class);
              final ApiException e = (ApiException) t;
              assertThat(e.httpStatus()).isEqualTo(status);
              assertThat(e.codes()).isEmpty();
              assertThat(e.messages()).isEmpty();
              assertThat(e.getCause()).isNull();
            });
  }

  // ---- (3) realtime outcome_unknown, never pinned before --------------------------------------

  @ParameterizedTest
  @EnumSource(RealtimeMode.class)
  void realtimeTimeoutHasOutcomeUnknownInBothModes(RealtimeMode mode) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient c =
            EmailAwesomeClient.builder()
                .apiKey("ea_test_key_123")
                .baseUrl(server.baseUrl())
                .sleeper(ms -> {})
                .jitter(() -> 0)
                .realtimeTimeouts(Duration.ofMillis(200), Duration.ofMillis(200))
                .build()) {
      server.fallback(Reply.json(200, "{}").delay(1500));
      assertThatThrownBy(() -> c.realtime().validate(EMAIL, mode))
          .isInstanceOfSatisfying(TimeoutException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    }
  }

  @ParameterizedTest
  @EnumSource(RealtimeMode.class)
  void realtimeConnectionErrorHasOutcomeUnknownInBothModes(RealtimeMode mode) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient c = quietClient(server)) {
      server.fallback(Reply.dropConnection());
      assertThatThrownBy(() -> c.realtime().validate(EMAIL, mode))
          .isInstanceOfSatisfying(
              ConnectionException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {500, 502, 503, 504})
  void realtime5xxHasOutcomeUnknownInBothModes(int status) {
    try (StubServer server = new StubServer();
        EmailAwesomeClient c = quietClient(server)) {
      server.fallback(Reply.json(status, "{\"errors\":[{\"code\":\"X\",\"message\":\"m\"}]}"));
      for (final RealtimeMode mode : RealtimeMode.values()) {
        assertThatThrownBy(() -> c.realtime().validate(EMAIL, mode))
            .isInstanceOfSatisfying(
                ServerException.class, e -> assertThat(e.outcomeUnknown()).isTrue());
      }
    }
  }

  private static EmailAwesomeClient quietClient(StubServer server) {
    return EmailAwesomeClient.builder()
        .apiKey("ea_test_key_123")
        .baseUrl(server.baseUrl())
        .sleeper(ms -> {})
        .jitter(() -> 0)
        .build();
  }
}
