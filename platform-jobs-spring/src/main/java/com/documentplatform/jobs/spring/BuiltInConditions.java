package com.documentplatform.jobs.spring;

import com.documentplatform.eraselog.EraseGuard;
import com.documentplatform.jobs.WorkGate;
import com.documentplatform.licensing.LicenceService;
import com.documentplatform.licensing.LicenceState;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.util.ClassUtils;

import java.util.List;

/**
 * The gate's conditions from the platform modules the app has: {@code erase-log} (the erase guard: closed after a
 * restore until the replay, or when the log cannot be reached) and {@code licence} (closed when the licence's state
 * stops intake: not started, or past its grace). Each module is optional; the nested classes load only when it is there.
 */
final class BuiltInConditions {

    private BuiltInConditions() {
    }

    static void add(List<WorkGate.Condition> out, ListableBeanFactory beans) {
        ClassLoader cl = BuiltInConditions.class.getClassLoader();
        if (ClassUtils.isPresent("com.documentplatform.eraselog.EraseGuard", cl)) EraseLogs.add(out, beans);
        if (ClassUtils.isPresent("com.documentplatform.licensing.LicenceService", cl)) Licences.add(out, beans);
    }

    private static final class EraseLogs {
        static void add(List<WorkGate.Condition> out, ListableBeanFactory beans) {
            EraseGuard guard = beans.getBeanProvider(EraseGuard.class).getIfUnique();
            if (guard != null) out.add(new EraseLogCondition(guard));
        }
    }

    private static final class Licences {
        static void add(List<WorkGate.Condition> out, ListableBeanFactory beans) {
            LicenceService service = beans.getBeanProvider(LicenceService.class).getIfUnique();
            if (service != null) out.add(new LicenceCondition(service));
        }
    }

    private record EraseLogCondition(EraseGuard guard) implements WorkGate.Condition {
        @Override
        public String name() {
            return "erase-log";
        }

        @Override
        public WorkGate.Decision check() {
            EraseGuard.State s = guard.state();
            return s.mayTakeWork() ? WorkGate.Decision.OPEN : WorkGate.Decision.closed(s.code(), "BLOCKED");
        }
    }

    private record LicenceCondition(LicenceService service) implements WorkGate.Condition {
        @Override
        public String name() {
            return "licence";
        }

        @Override
        public WorkGate.Decision check() {
            LicenceState state = service.status().state();
            return state.intakeAllowed() ? WorkGate.Decision.OPEN : WorkGate.Decision.closed(null, state.name());
        }
    }
}
