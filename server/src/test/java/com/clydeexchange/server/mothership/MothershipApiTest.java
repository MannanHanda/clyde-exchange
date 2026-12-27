package com.clydeexchange.server.mothership;

import com.clydeexchange.server.news.NewsFeed;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * The Mothership Protocol endpoints against a real exchange with the simulator on (its scheduler is
 * running, but the tests only read state the simulator is allowed to change).
 */
@SpringBootTest(properties = {"exchange.sim.enabled=true", "spring.datasource.url=jdbc:h2:mem:msp;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class MothershipApiTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private NewsFeed news;

    @Autowired
    private CrewReporter reporter;

    @Test
    void manifestIsMsp1WithTheBotsAsCrew() throws Exception {
        reporter.report(System.currentTimeMillis());
        mvc.perform(get("/api/mothership"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.protocol").value(1))
                .andExpect(jsonPath("$.app.name").value("Clyde Exchange"))
                .andExpect(jsonPath("$.capabilities", containsInAnyOrder("events", "crew")))
                .andExpect(jsonPath("$.status.metrics[*].label", contains("Volume", "Top mover", "Halted", "Bots")))
                .andExpect(jsonPath("$.crew[*].id", contains("simulator", "maker", "noise", "value", "momentum", "investor", "saver")))
                .andExpect(jsonPath("$.crew[0].hours", hasSize(24)))
                .andExpect(jsonPath("$.crew[6].can_run").value(true))
                .andExpect(jsonPath("$.crew[1].can_run").value(false))
                .andExpect(jsonPath("$.crew[6].state").value("ok"));
    }

    @Test
    void pausingABotShowsOnTheCrewDeckAndTheNewsWire() throws Exception {
        mvc.perform(post("/api/mothership/crew/momentum/pause").contentType(MediaType.APPLICATION_JSON).content("{\"paused\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.paused").value(true));
        mvc.perform(get("/api/mothership"))
                .andExpect(jsonPath("$.crew[?(@.id=='momentum')].state", contains("paused")))
                .andExpect(jsonPath("$.status.metrics[3].value").value("4/5"));
        mvc.perform(post("/api/mothership/crew/simulator/pause").contentType(MediaType.APPLICATION_JSON).content("{\"paused\":true}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/mothership")).andExpect(jsonPath("$.status.headline").value("Market simulator paused"));
        mvc.perform(post("/api/mothership/crew/nobody/pause").contentType(MediaType.APPLICATION_JSON).content("{\"paused\":true}"))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/mothership/crew/maker/run")).andExpect(status().isBadRequest());
        mvc.perform(post("/api/mothership/crew/saver/run")).andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true));
    }

    @Test
    void eventsFollowACursor() throws Exception {
        news.publish("MANN", "Technology", "Mannan Technologies wins a big contract", NewsFeed.Kind.GOOD);
        news.publish("MANN", "Technology", "Trading in MANN halted", NewsFeed.Kind.HALT);
        String body = mvc.perform(get("/api/mothership/events?after=0"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.events", hasSize(lessThanOrEqualTo(10))))
                .andExpect(jsonPath("$.events[-1].level").value("warn"))
                .andExpect(jsonPath("$.events[-1].text").value("MANN: Trading in MANN halted"))
                .andReturn().getResponse().getContentAsString();
        long cursor = Long.parseLong(body.replaceAll(".*\"cursor\":(\\d+).*", "$1"));
        mvc.perform(get("/api/mothership/events?after=" + cursor))
                .andExpect(jsonPath("$.cursor").value(cursor))
                .andExpect(jsonPath("$.events[?(@.id <= " + cursor + ")]", empty()));
    }
}
