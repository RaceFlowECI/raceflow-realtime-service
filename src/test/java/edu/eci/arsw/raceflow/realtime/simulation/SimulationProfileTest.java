package edu.eci.arsw.raceflow.realtime.simulation;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The simulation endpoints have no authentication, so they must only exist
 * when the {@code lab} profile is active. These tests load the real context
 * to guard that boundary: SimulationControllerTest builds the controller by
 * hand and would keep passing if the profile restriction were removed.
 */
@TestPropertySource(properties = "jwt.secret=test-only-jwt-secret-not-used-outside-tests")
class SimulationProfileTest {

    static boolean hasSimulateRoutes(ApplicationContext context) {
        RequestMappingHandlerMapping mapping =
                context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        return mapping.getHandlerMethods().keySet().stream()
                .flatMap(info -> info.getPatternValues().stream())
                .anyMatch(path -> path.startsWith("/api/simulate"));
    }

    @Nested
    @SpringBootTest
    class WithoutProfile {
        @Autowired
        ApplicationContext context;

        @Test
        void controllerAndRoutesAreAbsent() {
            assertThat(context.getBeansOfType(SimulationController.class)).isEmpty();
            assertThat(hasSimulateRoutes(context)).isFalse();
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("demo")
    class WithAnotherProfile {
        @Autowired
        ApplicationContext context;

        @Test
        void controllerAndRoutesAreAbsent() {
            assertThat(context.getBeansOfType(SimulationController.class)).isEmpty();
            assertThat(hasSimulateRoutes(context)).isFalse();
        }
    }

    @Nested
    @SpringBootTest
    @ActiveProfiles("lab")
    class WithLabProfile {
        @Autowired
        ApplicationContext context;

        @Test
        void controllerAndRoutesArePresent() {
            assertThat(context.getBeansOfType(SimulationController.class)).hasSize(1);
            assertThat(hasSimulateRoutes(context)).isTrue();
        }
    }
}
