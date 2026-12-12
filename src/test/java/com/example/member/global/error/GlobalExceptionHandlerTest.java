package com.example.member.global.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.member.global.common.ApiResponse;
import com.example.member.global.config.ClockConfig;
import com.example.member.global.ratelimit.RateLimitConfig;
import com.example.member.global.ratelimit.RateLimitExceededException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;

/**
 * sp-docs/plan/phase1.md §5 M-02 의 "검증" 표와 sp-docs/conventions.md §6.1 의 예외-코드 표를
 * 테스트로 옮긴 것이다. 토큰 인증의 거부가 싣는 {@code WWW-Authenticate} 는
 * sp-docs/plan/phase2-auth-member.md 의 M-25 가 더했다.
 *
 * <p>M-02 에는 아직 컨트롤러가 없으므로 예외를 던질 대상을 이 테스트 안에 둔다. 중첩 클래스는
 * 컴포넌트 스캔 대상이 아니라 {@code @Import} 로 등록한다. {@code GlobalExceptionHandler} 는
 * {@code @WebMvcTest} 슬라이스가 {@code @RestControllerAdvice} 를 포함하므로 그대로 붙는다.
 *
 * <p>{@code addFilters = false} — SecurityConfig 는 M-04 의 산출물이므로 지금은 Boot 의 기본
 * 필터 체인이 모든 요청에 인증을 요구한다. 여기서 검증하는 것은 예외 변환이고 경로별 인가는
 * M-04 가 본다 (sp-docs/security.md §5.1.1).
 *
 * <p><b>{@code controllers} 로 슬라이스를 이 테스트의 컨트롤러 하나로 좁힌다</b>
 * (sp-docs/conventions.md §9.1). 인자 없는 {@code @WebMvcTest} 는 업무 컨트롤러를 올리면서
 * 그 의존(서비스)은 올리지 않으므로, 기능 단계가 컨트롤러를 추가할 때 이 컨텍스트가 기동에
 * 실패한다.
 *
 * <p><b>{@code RateLimitConfig}·{@code ClockConfig} 를 함께 {@code @Import} 한다</b> (M-15).
 * 슬라이스는 {@code WebMvcConfigurer} 인 {@code WebConfig} 를 올리는데, 그것이 요청 수 제한
 * 인터셉터에 거는 제한기 빈은 일반 {@code @Configuration} 이 만들어 슬라이스가 스캔하지 않는다.
 * 이 테스트의 경로({@code /test/**})는 요청 수 제한의 대상이 아니다.
 */
@WebMvcTest(controllers = GlobalExceptionHandlerTest.ExceptionTestController.class)
@Import({GlobalExceptionHandlerTest.ExceptionTestController.class, RateLimitConfig.class, ClockConfig.class})
@AutoConfigureMockMvc(addFilters = false)
@ActiveProfiles("test")
class GlobalExceptionHandlerTest {

	@Autowired
	private MockMvc mockMvc;

	/**
	 * 토큰 인증의 거부가 아닌 {@code BusinessException} 의 응답은 {@code WWW-Authenticate} 를 싣지 않는다
	 * (sp-docs/api-contract.md §8.5 의 「{@code WWW-Authenticate}」). 처리기가 403 이 아닌 4xx 에도 싣는 구현이
	 * 여기서 빨개진다. 그 단언은 sp-docs/plan/phase2-auth-member.md 의 M-25 가 더했다.
	 */
	@Test
	@DisplayName("BusinessException(M003) 은 409 와 M003 으로 변환되고 WWW-Authenticate 를 싣지 않는다")
	void 업무_예외_M003() throws Exception {
		mockMvc.perform(get("/test/error/nickname-duplicated"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.data").doesNotExist())
				.andExpect(jsonPath("$.error.code").value("M003"))
				.andExpect(jsonPath("$.error.message").value("이미 사용 중인 닉네임입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)))
				.andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
	}

	@Test
	@DisplayName("BusinessException(M006) 은 409 와 M006 으로 변환된다")
	void 업무_예외_M006() throws Exception {
		mockMvc.perform(get("/test/error/already-registered"))
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("M006"))
				.andExpect(jsonPath("$.error.message").value("이미 프로필이 등록된 계정입니다."));
	}

	/**
	 * 처리기가 낸 403 은 {@code WWW-Authenticate} 를 싣지 않는다 — 토큰을 거부한 것이 아니다
	 * (sp-docs/api-contract.md §8.5 의 「{@code WWW-Authenticate}」). 처리기는 코드로 실으므로 대응표에 이 코드가
	 * 들어가도 여기서 빨개진다. 그 단언은 sp-docs/plan/phase2-auth-member.md 의 M-25 가 더했다.
	 */
	@Test
	@DisplayName("BusinessException(A004) 은 403 과 A004 로 변환되고 WWW-Authenticate 를 싣지 않는다")
	void 업무_예외_A004() throws Exception {
		mockMvc.perform(get("/test/error/access-denied"))
				.andExpect(status().isForbidden())
				.andExpect(jsonPath("$.error.code").value("A004"))
				.andExpect(jsonPath("$.error.message").value("권한이 없습니다."))
				.andExpect(header().doesNotExist(HttpHeaders.WWW_AUTHENTICATE));
	}

	/**
	 * 인자 해석이 토큰을 거부한 {@code BusinessException} 은 그 코드의 챌린지 하나를 {@code WWW-Authenticate} 로
	 * 싣는다 (sp-docs/api-contract.md §8.5) — sp-docs/plan/phase2-auth-member.md 의 M-25 가 이 줄에 그 거부를
	 * 맡겼다. HTTP 로는 그 거부에 닿지 않아(필터가 먼저 끊는다 — 같은 정의) 처리기를 테스트 컨트롤러로 본다.
	 * 헤더의 값 목록이 그 하나와 같은지 본다.
	 *
	 * <p>로그는 다른 {@code BusinessException} 과 같은 {@code warn} 하나다 — 이 갈래가 ERROR 경보를 만들면
	 * 클라이언트의 흔한 실패가 원인이 서버에 있는 500 과 구별되지 않는다 (sp-docs/conventions.md §6.1).
	 */
	@Test
	@DisplayName("BusinessException(A001) 은 401 A001 이고 WWW-Authenticate 가 Bearer realm=\"sp\" 하나이며 WARN 로그 하나만 남긴다")
	void 토큰_인증의_거부는_챌린지_하나를_싣고_WARN_이다() throws Exception {
		Logger handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		Level original = handlerLogger.getLevel();
		// 수집 결과가 주변 설정에 좌우되지 않게 수준을 이 테스트 안에서 정한다
		handlerLogger.setLevel(Level.TRACE);
		handlerLogger.addAppender(appender);
		try {
			mockMvc.perform(get("/test/error/unauthorized"))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.success").value(false))
					.andExpect(jsonPath("$.error.code").value("A001"))
					.andExpect(jsonPath("$.error.message").value("인증이 필요합니다."))
					.andExpect(header().stringValues(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"sp\""));
		} finally {
			handlerLogger.detachAppender(appender);
			handlerLogger.setLevel(original);
			appender.stop();
		}

		assertThat(수집된_수준(appender))
				.as("WARN 하나여야 한다 — 비어 있으면 로그 수집이 안 된 것이고, ERROR 가 섞이면 이 갈래가 경보를 만든다")
				.containsExactly(Level.WARN);
	}

	/**
	 * {@code A002} 의 {@code BusinessException} 도 그 코드의 챌린지 하나를 싣는다 — 처리기는 대응표의 값을 싣는다
	 * (sp-docs/api-contract.md §8.5 의 「{@code WWW-Authenticate}」). 처리기가 대응표를 읽지 않고 401 이면 한 글자를
	 * 싣는 구현을 이 줄이 잡는다 — 위 {@code A001} 의 줄만으로는 그 구현이 드러나지 않는다.
	 *
	 * <p>sp-docs/plan/phase2-auth-member.md M-25 의 검증표 밖이다 — M-25 의 구현 중에 오케스트레이터가 더하기로
	 * 정했다(2026-12-12). 그날 읽은 코드에서 처리기에 닿는 토큰 거부는 인자 해석의 {@code A001} 이었다. 로그는 위
	 * 줄과 같은 {@code warn} 하나다.
	 */
	@Test
	@DisplayName("BusinessException(A002) 은 401 A002 이고 WWW-Authenticate 가 Bearer realm=\"sp\", error=\"invalid_token\" 하나이며 WARN 로그 하나만 남긴다")
	void 토큰_인증의_거부_A002_는_대응표의_챌린지_하나를_싣고_WARN_이다() throws Exception {
		Logger handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		Level original = handlerLogger.getLevel();
		// 수집 결과가 주변 설정에 좌우되지 않게 수준을 이 테스트 안에서 정한다
		handlerLogger.setLevel(Level.TRACE);
		handlerLogger.addAppender(appender);
		try {
			mockMvc.perform(get("/test/error/invalid-token"))
					.andExpect(status().isUnauthorized())
					.andExpect(jsonPath("$.success").value(false))
					.andExpect(jsonPath("$.error.code").value("A002"))
					.andExpect(jsonPath("$.error.message").value("유효하지 않은 토큰입니다."))
					.andExpect(header().stringValues(HttpHeaders.WWW_AUTHENTICATE,
							"Bearer realm=\"sp\", error=\"invalid_token\""));
		} finally {
			handlerLogger.detachAppender(appender);
			handlerLogger.setLevel(original);
			appender.stop();
		}

		assertThat(수집된_수준(appender))
				.as("WARN 하나여야 한다 — 비어 있으면 로그 수집이 안 된 것이고, ERROR 가 섞이면 이 갈래가 경보를 만든다")
				.containsExactly(Level.WARN);
	}

	@Test
	@DisplayName("@Valid 검증 실패는 400 C001 이고 fieldErrors 에 필드별 메시지가 담긴다")
	void 검증_실패는_C001() throws Exception {
		mockMvc.perform(post("/test/valid")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"nickname\": \"\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(greaterThan(0))))
				.andExpect(jsonPath("$.error.fieldErrors[*].field").exists())
				.andExpect(jsonPath("$.error.fieldErrors[*].message").exists());
	}

	@Test
	@DisplayName("검증 실패 응답에 입력값이 되돌아오지 않는다")
	void 검증_실패는_입력값을_되돌려주지_않는다() throws Exception {
		MvcResult result = mockMvc.perform(post("/test/valid")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"nickname\": \"너무-긴-닉네임-원문-그대로-되돌아오면-안-된다\"}"))
				.andExpect(status().isBadRequest())
				.andReturn();

		assertThat(result.getResponse().getContentAsString())
				.as("rejectedValue 를 담으면 사용자가 보낸 원문이 응답에 실린다 (§7)")
				.doesNotContain("너무-긴-닉네임-원문-그대로-되돌아오면-안-된다");
	}

	/**
	 * {@code @RequestParam} 에 걸린 제약이 깨졌다 —
	 * {@code HandlerMethodValidationException}.
	 *
	 * <p>바인딩이 일어난 뒤의 오류이므로 {@code fieldErrors} 가 1건 이상이다
	 * (sp-docs/conventions.md §6.1).
	 */
	@Test
	@DisplayName("파라미터 제약 위반은 400 C001 이고 fieldErrors 가 비어있지 않다")
	void 파라미터_제약_위반은_C001() throws Exception {
		mockMvc.perform(get("/test/validated-param").param("nickname", ""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(greaterThan(0))))
				.andExpect(jsonPath("$.error.fieldErrors[0].field").value("nickname"));
	}

	/**
	 * 필수 쿼리 파라미터가 빠졌다 — {@code MissingServletRequestParameterException}.
	 *
	 * <p><b>{@code fieldErrors} 는 빈 배열이다.</b> 바인딩 자체가 일어나지 않아 담을 필드가
	 * 없다 (sp-docs/api-contract.md §2.3).
	 */
	@Test
	@DisplayName("필수 파라미터 누락은 400 C001 이고 fieldErrors 가 빈 배열이다")
	void 필수_파라미터_누락은_C001_빈_fieldErrors() throws Exception {
		mockMvc.perform(get("/test/required-param"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	/**
	 * 본문을 읽을 수 없다 — {@code HttpMessageNotReadableException}.
	 *
	 * <p>이 핸들러가 없으면 마지막 그물에 걸려 <b>500 {@code C005}</b> 가 된다 — 클라이언트가
	 * 보낸 깨진 본문을 서버 장애로 보고하는 셈이다.
	 */
	@Test
	@DisplayName("깨진 JSON 본문은 400 C001 이고 fieldErrors 가 빈 배열이며 본문이 되돌아오지 않는다")
	void 깨진_본문은_C001() throws Exception {
		MvcResult result = mockMvc.perform(post("/test/valid")
						.contentType(MediaType.APPLICATION_JSON)
						.content("{\"nickname\": \"되돌아오면-안-되는-원문\""))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)))
				.andReturn();

		assertThat(result.getResponse().getContentAsString())
				.as("파싱 실패 메시지에는 본문 일부가 들어 있다. 그대로 내보내면 입력 원문이 실린다")
				.doesNotContain("되돌아오면-안-되는-원문");
	}

	@Test
	@DisplayName("성공 응답은 success = true 이고 error 가 null 이다")
	void 성공_응답() throws Exception {
		mockMvc.perform(get("/test/success"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.success").value(true))
				.andExpect(jsonPath("$.data.value").value("ok"))
				.andExpect(jsonPath("$.error").isEmpty());
	}

	@Test
	@DisplayName("예상치 못한 RuntimeException 은 500 C005 이고 본문에 스택트레이스·SQL 이 없다")
	void 예상치_못한_예외는_C005() throws Exception {
		MvcResult result = mockMvc.perform(get("/test/error/unexpected"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.error.code").value("C005"))
				.andExpect(jsonPath("$.error.message").value("서버 내부 오류가 발생했습니다."))
				.andReturn();

		assertThat(result.getResponse().getContentAsString())
				.as("예외 메시지를 그대로 내보내면 SQL·내부 정보가 새어 나간다 (§8)")
				.doesNotContain("select", "nickname", "com.example.member", "java.lang");
	}

	@Test
	@DisplayName("파라미터 타입이 맞지 않으면 400 C002 다")
	void 타입_불일치는_C002() throws Exception {
		mockMvc.perform(get("/test/type-mismatch").param("accountId", "not-a-number"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.error.code").value("C002"))
				.andExpect(jsonPath("$.error.message").value("잘못된 타입의 값입니다."));
	}

	@Test
	@DisplayName("지원하지 않는 HTTP 메서드는 405 C003 이다")
	void 지원하지_않는_메서드는_C003() throws Exception {
		mockMvc.perform(delete("/test/success"))
				.andExpect(status().isMethodNotAllowed())
				.andExpect(jsonPath("$.error.code").value("C003"))
				.andExpect(jsonPath("$.error.message").value("지원하지 않는 HTTP 메서드입니다."));
	}

	@Test
	@DisplayName("매핑되지 않은 경로는 404 C004 다")
	void 없는_경로는_C004() throws Exception {
		mockMvc.perform(get("/test/no-such-path"))
				.andExpect(status().isNotFound())
				.andExpect(jsonPath("$.error.code").value("C004"))
				.andExpect(jsonPath("$.error.message").value("요청한 리소스를 찾을 수 없습니다."));
	}

	/**
	 * 본문이 있는데 {@code Content-Type} 이 없다 — {@code HttpMediaTypeNotSupportedException}.
	 *
	 * <p><b>클라이언트 오류이므로 415 다</b> (sp-docs/api-contract.md §8.1). 이 핸들러가 없으면
	 * 마지막 그물에 걸려 <b>500 {@code C005}</b> 가 된다.
	 */
	@Test
	@DisplayName("본문이 있는데 Content-Type 이 없으면 415 C006 이다")
	void content_type_없음은_C006() throws Exception {
		mockMvc.perform(post("/test/valid")
						.content("{\"nickname\": \"홍길동\"}"))
				.andExpect(status().isUnsupportedMediaType())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.data").doesNotExist())
				.andExpect(jsonPath("$.error.code").value("C006"))
				.andExpect(jsonPath("$.error.message").value("지원하지 않는 미디어 타입입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	@Test
	@DisplayName("JSON 이 아닌 Content-Type 도 415 C006 이다")
	void json_이_아닌_content_type_은_C006() throws Exception {
		mockMvc.perform(post("/test/valid")
						.contentType(MediaType.TEXT_PLAIN)
						.content("{\"nickname\": \"홍길동\"}"))
				.andExpect(status().isUnsupportedMediaType())
				.andExpect(jsonPath("$.error.code").value("C006"))
				.andExpect(jsonPath("$.error.message").value("지원하지 않는 미디어 타입입니다."));
	}

	/**
	 * {@code Accept} 로 JSON 을 받을 수 없다 — {@code HttpMediaTypeNotAcceptableException}.
	 *
	 * <p><b>응답의 {@code Content-Type} 을 JSON 으로 못박는다.</b> 협상에 맡기면 이 핸들러의
	 * 응답 자체가 다시 실패해 본문 없이 나간다 (sp-docs/conventions.md §6.1). 그래서 응답
	 * 헤더까지 단언한다 — 상태와 코드만 보면 못박기를 지워도 통과한다.
	 */
	@Test
	@DisplayName("Accept 로 JSON 을 받을 수 없으면 406 C007 이고 본문이 JSON 으로 나간다")
	void 받을_수_없는_accept_는_C007() throws Exception {
		mockMvc.perform(get("/test/success").accept(MediaType.APPLICATION_XML))
				.andExpect(status().isNotAcceptable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.error.code").value("C007"))
				.andExpect(jsonPath("$.error.message").value("응답할 수 있는 형식이 없습니다."));
	}

	/**
	 * 크기 한도를 넘은 multipart — {@code MaxUploadSizeExceededException}.
	 *
	 * <p><b>예외를 테스트 컨트롤러가 직접 던진다.</b> 실서버에서는 서블릿 컨테이너가 한도를 집행할
	 * 때 이 예외가 나는데 {@code MockMvc} 는 그 한도를 거치지 않는다 (sp-docs/conventions.md §6.1
	 * 의 블록인용). 여기서 보는 것은 예외에서 코드로의 매핑이다.
	 *
	 * <p>{@code MultipartException} 의 하위 타입이다. 상위 타입의 핸들러만 있으면 이 요청이 400
	 * {@code C001} 이 되므로 413 {@code C008} 단언이 그 실수를 잡는다.
	 */
	@Test
	@DisplayName("multipart 크기 한도 위반은 413 C008 이고 fieldErrors 가 빈 배열이다")
	void multipart_크기_위반은_C008() throws Exception {
		mockMvc.perform(post("/test/multipart/too-large"))
				.andExpect(status().is(413))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.data").doesNotExist())
				.andExpect(jsonPath("$.error.code").value("C008"))
				.andExpect(jsonPath("$.error.message").value("요청 크기가 허용 한도를 넘었습니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	/** multipart 를 해석하지 못했다 — {@code MultipartException}. 위와 같은 이유로 직접 던진다. */
	@Test
	@DisplayName("해석할 수 없는 multipart 는 400 C001 이고 fieldErrors 가 빈 배열이다")
	void multipart_해석_실패는_C001() throws Exception {
		mockMvc.perform(post("/test/multipart/unparsable"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	/**
	 * 필요한 파트가 없다 — {@code MissingServletRequestPartException}. 이 예외는 인자 해석에서
	 * 나므로 {@code MockMvc} 로 그대로 일으킨다.
	 */
	@Test
	@DisplayName("필요한 파트가 빠진 multipart 는 400 C001 이고 fieldErrors 가 빈 배열이다")
	void 파트_누락은_C001() throws Exception {
		mockMvc.perform(multipart("/test/multipart/part"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.error.code").value("C001"))
				.andExpect(jsonPath("$.error.message").value("잘못된 입력값입니다."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	/**
	 * 요청 수 제한 초과 — 429 {@code C009} 이고 {@code fieldErrors} 는 빈 배열, {@code Retry-After}
	 * 헤더에 제한기가 정한 초가 실린다 (sp-docs/conventions.md §6.1, sp-docs/api-contract.md §8.1 의
	 * {@code C009} 문단·§9.13).
	 *
	 * <p>예외를 테스트 컨트롤러가 직접 던진다. 여기서 보는 것은 예외에서 응답으로의 매핑이고, 제한기가
	 * 실제 경로에서 이 예외를 내는 것은 {@code MemberControllerTest} 가 본다.
	 */
	@Test
	@DisplayName("요청 수 제한 초과는 429 C009 이고 fieldErrors 가 빈 배열이며 Retry-After 를 싣는다")
	void 요청_수_제한_초과는_C009() throws Exception {
		mockMvc.perform(get("/test/error/rate-limited"))
				.andExpect(status().isTooManyRequests())
				.andExpect(header().string(HttpHeaders.RETRY_AFTER, "37"))
				.andExpect(jsonPath("$.success").value(false))
				.andExpect(jsonPath("$.data").doesNotExist())
				.andExpect(jsonPath("$.error.code").value("C009"))
				.andExpect(jsonPath("$.error.message").value("요청이 너무 많습니다. 잠시 후 다시 시도해 주세요."))
				.andExpect(jsonPath("$.error.fieldErrors", hasSize(0)));
	}

	/**
	 * <b>상태 코드보다 로그가 더 문제다</b> (sp-docs/api-contract.md §8.1). 마지막 그물은
	 * {@code log.error} 로 스택트레이스를 남긴다.
	 *
	 * <p><b>로그 수준은 양쪽 방향을 다 단언한다</b> (sp-docs/conventions.md §6.1). 클라이언트
	 * 오류가 ERROR 가 아니라는 단언만 두면 반대 방향이 열린다 — 마지막 그물을 {@code warn} 으로
	 * 낮추는 변경을 아무것도 잡지 못하고, 그러면 원인이 서버에 있는 500 이 ERROR 경보를 전혀
	 * 만들지 않는다.
	 *
	 * <p>상태 코드와 응답 본문은 위의 테스트들이 본다. 여기서는 로그 수준만 본다.
	 *
	 * <p>수집한 수준을 한 묶음으로 합치면 어느 요청이 낸 것인지 알 수 없으므로, 요청 묶음마다
	 * 따로 수집해 각 묶음에 단언을 붙인다.
	 *
	 * <p><b>multipart 예외도 같은 자리의 문제다</b> (sp-docs/conventions.md §6.1). 핸들러가 없던
	 * 때 실서버에서 한도를 넘는 multipart 가 마지막 그물의 ERROR 로그를 남겼다 (M-14 가 넣기 전에
	 * 쟀다). 클라이언트 오류이므로 {@code warn} 이다.
	 *
	 * <p><b>요청 수 제한 초과도 {@code warn} 이다</b> — 다른 클라이언트 오류와 같은 수준이다
	 * (§6.1 의 {@code C009} 문단). 제한에 걸린 요청이 ERROR 경보를 만들면 공격 중에 경보가 쏟아진다.
	 */
	@Test
	@DisplayName("미디어 타입·multipart·요청 수 제한 예외는 ERROR 로그를 남기지 않고 마지막 그물은 ERROR 로그를 남긴다")
	void 로그_수준은_마지막_그물에서만_ERROR_다() throws Exception {
		Logger handlerLogger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		Level original = handlerLogger.getLevel();
		// 수집 결과가 주변 설정에 좌우되지 않게 수준을 이 테스트 안에서 정한다
		handlerLogger.setLevel(Level.TRACE);
		handlerLogger.addAppender(appender);
		List<Level> 미디어_타입_수준;
		List<Level> multipart_수준;
		List<Level> 제한_수준;
		List<Level> 마지막_그물_수준;
		try {
			mockMvc.perform(post("/test/valid").content("{}"));
			mockMvc.perform(get("/test/success").accept(MediaType.APPLICATION_XML));
			미디어_타입_수준 = 수집된_수준(appender);

			appender.list.clear();
			mockMvc.perform(post("/test/multipart/too-large"));
			mockMvc.perform(post("/test/multipart/unparsable"));
			mockMvc.perform(multipart("/test/multipart/part"));
			multipart_수준 = 수집된_수준(appender);

			appender.list.clear();
			mockMvc.perform(get("/test/error/rate-limited"));
			제한_수준 = 수집된_수준(appender);

			appender.list.clear();
			mockMvc.perform(get("/test/error/unexpected"));
			마지막_그물_수준 = 수집된_수준(appender);
		} finally {
			handlerLogger.detachAppender(appender);
			handlerLogger.setLevel(original);
			appender.stop();
		}

		assertThat(미디어_타입_수준)
				.as("둘 다 핸들러에 걸려야 한다. 비어 있으면 로그 수집이 안 된 것이다")
				.hasSize(2);
		assertThat(미디어_타입_수준)
				.as("클라이언트 실수가 ERROR 경보를 만들면 안 된다")
				.doesNotContain(Level.ERROR);
		assertThat(multipart_수준)
				.as("셋 다 핸들러에 걸려야 한다. 비어 있으면 로그 수집이 안 된 것이다")
				.hasSize(3);
		assertThat(multipart_수준)
				.as("multipart 예외는 클라이언트 오류이므로 warn 이다 — ERROR 경보를 만들면 안 된다")
				.containsOnly(Level.WARN);
		assertThat(제한_수준)
				.as("요청 수 제한 초과는 다른 클라이언트 오류와 같은 warn 이다")
				.containsExactly(Level.WARN);
		assertThat(마지막_그물_수준)
				.as("마지막 그물을 warn 으로 낮추면 원인이 서버에 있는 500 이 ERROR 경보를 만들지 않는다")
				.containsExactly(Level.ERROR);
	}

	private static List<Level> 수집된_수준(ListAppender<ILoggingEvent> appender) {
		return appender.list.stream().map(ILoggingEvent::getLevel).toList();
	}

	@RestController
	@RequestMapping("/test")
	static class ExceptionTestController {

		@GetMapping("/error/nickname-duplicated")
		void nicknameDuplicated() {
			throw new BusinessException(ErrorCode.NICKNAME_DUPLICATED);
		}

		@GetMapping("/error/already-registered")
		void alreadyRegistered() {
			throw new BusinessException(ErrorCode.MEMBER_ALREADY_REGISTERED);
		}

		@GetMapping("/error/access-denied")
		void accessDenied() {
			throw new BusinessException(ErrorCode.ACCESS_DENIED);
		}

		/** 인자 해석이 인증이 없을 때 던지는 것과 같은 예외다 ({@code CurrentMemberArgumentResolver}). */
		@GetMapping("/error/unauthorized")
		void unauthorized() {
			throw new BusinessException(ErrorCode.UNAUTHORIZED);
		}

		/** 처리기가 대응표의 값을 싣는지 보는 {@code A002} 다. */
		@GetMapping("/error/invalid-token")
		void invalidToken() {
			throw new BusinessException(ErrorCode.INVALID_TOKEN);
		}

		@GetMapping("/error/rate-limited")
		void rateLimited() {
			throw new RateLimitExceededException("check-nickname", 37);
		}

		@GetMapping("/error/unexpected")
		void unexpected() {
			throw new IllegalStateException("select nickname from member where account_id = 1");
		}

		@GetMapping("/type-mismatch")
		void typeMismatch(@RequestParam Long accountId) {
		}

		@GetMapping("/required-param")
		void requiredParam(@RequestParam String nickname) {
		}

		@GetMapping("/validated-param")
		void validatedParam(@RequestParam @NotBlank @Size(max = 10) String nickname) {
		}

		@GetMapping("/success")
		ApiResponse<Payload> success() {
			return ApiResponse.success(new Payload("ok"));
		}

		@PostMapping("/valid")
		ApiResponse<Payload> valid(@Valid @RequestBody SampleRequest request) {
			return ApiResponse.success(new Payload("ok"));
		}

		@PostMapping("/multipart/too-large")
		void multipartTooLarge() {
			throw new MaxUploadSizeExceededException(1024 * 1024);
		}

		@PostMapping("/multipart/unparsable")
		void multipartUnparsable() {
			throw new MultipartException("Failed to parse multipart servlet request");
		}

		@PostMapping("/multipart/part")
		ApiResponse<Payload> multipartPart(@RequestPart("file") MultipartFile file) {
			return ApiResponse.success(new Payload("ok"));
		}

		record Payload(String value) { }

		record SampleRequest(@NotBlank @Size(max = 10) String nickname) { }

	}

}
