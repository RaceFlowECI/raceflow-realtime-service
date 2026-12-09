package edu.eci.arsw.raceflow.realtime;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "jwt.secret=test-only-jwt-secret-not-used-outside-tests")
class RealtimeApplicationTests {
    @Test
    void contextLoads() {}
}
