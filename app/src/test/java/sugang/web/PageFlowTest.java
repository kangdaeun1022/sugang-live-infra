package sugang.web;

import jakarta.servlet.http.Cookie;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import sugang.TestcontainersConfig;
import sugang.participant.ParticipantCookie;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class PageFlowTest {

    @Autowired
    MockMvc mvc;

    @Test
    void 닉네임부터_세트_생성_연습_신청까지_화면이_이어진다() throws Exception {
        mvc.perform(get("/")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("연습 모드")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("href=\"/battle\"")));
        mvc.perform(get("/battle")).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("닉네임 정하기")));

        MvcResult nickname = mvc.perform(post("/nickname").param("nickname", "대운").param("next", "/sets/new"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location", "/sets/new"))
                .andReturn();
        Cookie cookie = cookieFrom(nickname);

        MvcResult created = mvc.perform(post("/sets").cookie(cookie)
                        .param("title", "컴공 2학년")
                        .param("code", "329810", "")
                        .param("division", "1", "")
                        .param("name", "데이터베이스", "")
                        .param("credit", "3", "")
                        .param("schedule", "금1,2,3", ""))
                .andExpect(status().is3xxRedirection())
                .andReturn();
        String setPath = created.getResponse().getRedirectedUrl();
        assertThat(setPath).matches("/sets/[A-Z2-9]{8}");

        mvc.perform(get(setPath)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("데이터베이스")));

        String attemptPath = mvc.perform(post(setPath + "/attempts").cookie(cookie))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(attemptPath).cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-opens-at")));

        mvc.perform(post("/api" + attemptPath + "/apply").param("courseId", "1").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.result").exists());
        mvc.perform(get(attemptPath + "/result").cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("연습 결과")));

        // 우리끼리 라운드: 만들기 -> 대기실 -> 단국대 화면
        String setCode = setPath.substring("/sets/".length());
        mvc.perform(get("/rounds/new").param("set", setCode).cookie(cookie)).andExpect(status().isOk());
        String opensAt = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Seoul")).plusMinutes(10)
                .withSecond(0).withNano(0).toString();
        String roundPath = mvc.perform(post("/rounds").cookie(cookie).param("set", setCode).param("title", "라운드")
                        .param("opensAt", opensAt).param("minutes", "3").param("ratio", "30"))
                .andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(roundPath).matches("/rounds/[A-Z2-9]{8}");
        mvc.perform(get(roundPath).cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("참가 완료")));
        mvc.perform(get(roundPath + "/play").cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("수강계획도우미")));
        mvc.perform(get(roundPath + "/result")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/api" + roundPath + "/status")).andExpect(status().isOk())
                .andExpect(jsonPath("$.participants").value(1));
    }

    @Test
    void 기본_화면_세트는_기본_연습_화면을_쓴다() throws Exception {
        Cookie cookie = cookieFrom(mvc.perform(post("/nickname").param("nickname", "대운")).andReturn());
        String setPath = mvc.perform(post("/sets").cookie(cookie).param("title", "기본").param("skin", "BASIC")
                        .param("code", "A1").param("name", "과목"))
                .andReturn().getResponse().getRedirectedUrl();
        String attemptPath = mvc.perform(post(setPath + "/attempts").cookie(cookie))
                .andReturn().getResponse().getRedirectedUrl();
        mvc.perform(get(attemptPath).cookie(cookie)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"practice\"")));
    }

    @Test
    void 없는_라운드는_404() throws Exception {
        mvc.perform(get("/rounds/ZZZZZZZZ")).andExpect(status().isNotFound());
        mvc.perform(get("/rounds/bad")).andExpect(status().isNotFound());
    }

    @Test
    void 세트_입력이_틀리면_입력값을_유지한_채_다시_보여준다() throws Exception {
        Cookie cookie = cookieFrom(mvc.perform(post("/nickname").param("nickname", "대운")).andReturn());

        mvc.perform(post("/sets").cookie(cookie)
                        .param("title", "세트")
                        .param("code", "bad code")
                        .param("division", "1")
                        .param("name", "남겨질과목명")
                        .param("credit", "3")
                        .param("schedule", ""))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("1행")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("남겨질과목명")));
    }

    @Test
    void 쿠키_없이_신청하면_401() throws Exception {
        mvc.perform(post("/api/attempts/1/apply").param("courseId", "1")).andExpect(status().isUnauthorized());
    }

    @Test
    void 외부_주소로는_리다이렉트하지_않는다() throws Exception {
        mvc.perform(post("/nickname").param("nickname", "대운").param("next", "//evil.example"))
                .andExpect(header().string("Location", "/"));
    }

    @Test
    void 시각_API는_캐시를_막는다() throws Exception {
        mvc.perform(get("/api/time"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.now").isNumber());
    }

    private static Cookie cookieFrom(MvcResult result) {
        String setCookie = result.getResponse().getHeader("Set-Cookie");
        String value = setCookie.substring(setCookie.indexOf('=') + 1, setCookie.indexOf(';'));
        return new Cookie(ParticipantCookie.NAME, value);
    }
}
