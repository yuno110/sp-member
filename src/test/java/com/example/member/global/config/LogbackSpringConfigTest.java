package com.example.member.global.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.InstanceOfAssertFactories.STRING;
import static org.mockito.BDDMockito.willAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.IThrowableProxy;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.Appender;
import ch.qos.logback.core.ConsoleAppender;
import ch.qos.logback.core.read.ListAppender;
import com.example.member.global.error.GlobalExceptionHandler;
import com.example.member.member.dto.ProfileCreateRequest;
import com.example.member.member.repository.MemberRepository;
import com.example.member.member.service.MemberService;
import com.example.member.support.TestTokenFactory;
import java.io.InputStream;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import javax.sql.DataSource;
import javax.xml.parsers.DocumentBuilderFactory;
import org.assertj.core.api.SoftAssertions;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.ClassUtils;
import org.springframework.util.StringUtils;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/**
 * {@code src/main/resources/logback-spring.xml} 이 프로필 등록·닉네임 변경의 UNIQUE 충돌({@code uk_member_nickname}·
 * {@code uk_member_account_id})에 Hibernate 가 남기는 ERROR 줄만 버리는지 <b>실제 Hibernate 출력</b>으로 본다
 * (sp-docs/plan/phase2-auth-member.md M-17, sp-docs/conventions.md §8.1, sp-docs/tech-stack.md §4.8).
 *
 * <p><b>필터를 손으로 붙이지 않는다.</b> 받는 쪽은 로거에 단 {@link ListAppender} 이고, 필터는 Boot 가 읽은 설정 파일이 로거
 * 컨텍스트에 건 것이다 — TurboFilter 는 appender 로 가기 전에 로거 컨텍스트에서 판정하므로 버린 줄은 이 appender 에도 오지
 * 않는다. 그래서 설정 파일을 지우거나 필터 줄을 뺀 변이에서 충돌의 「ERROR 0」 이 빨개진다.
 *
 * <p><b>WARN 과 다른 ERROR 를 함께 단언한다.</b> 로거를 끄거나 수준을 올린 변이에서는 「ERROR 0」 이 녹색이다 — 실패할 수 없는
 * 단언이 되지 않게(sp-docs/process/review-policy.md §4.1) 같은 충돌의 WARN 한 줄과, 열 폭 위반의 ERROR 한 줄이 남는 것을 본다.
 *
 * <p><b>충돌은 H2 의 실제 위반이다.</b> 사전 검사의 대역이 그 행을 다른 커넥션에서 커밋한 뒤 「없음」 을 돌려준다 — 그러면 이
 * 요청의 INSERT·UPDATE 가 그 제약에 실제로 걸린다. {@code MemberServiceTest} 의 「확인–커밋 사이의 경합」 과 같은 자리를 연다.
 * 스파이의 나머지 메서드는 실제 빈에 위임하고, 스텁은 테스트가 끝나면 지워진다.
 *
 * <p><b>닉네임은 ASCII 로 쓴다.</b> H2 는 위반 문면에서 ASCII 밖의 문자를 유니코드 이스케이프로 싣는다 — 한글 닉네임
 * {@code 등록경합닉} 이 {@code U&'\\b4f1\\b85d\\acbd\\d569\\b2c9'} 로 실렸다(M-17 이 고치기 전에 쟀다). 한글이면 그 줄에 닉네임의
 * 글자가 그대로 있지 않아 「어느 줄에도 그 닉네임이 없다」 가 그 줄을 보지 못한다.
 *
 * <p>로거 이름은 리터럴로 적는다 — 필터의 상수를 가져다 쓰면 그 상수를 바꾼 변이에서 받는 쪽이 함께 움직인다. 받은 줄은 이
 * 테스트의 스레드 것만 본다 — MockMvc 는 부르는 스레드에서 요청을 처리한다.
 *
 * <p>픽스처의 {@code accountId} 는 341~349 를 쓴다(M-17). <b>정리는 seed 를 뺀 전체 행을 지운다</b> — sp-docs/tech-stack.md
 * §5.3 이 적은 member 의 방식이다. 다른 커넥션에서 넣은 행은 요청의 롤백과 무관하게 커밋되어 남으므로, 정리가 지우지 않으면 같은
 * JVM 의 다음 테스트에 남는다.
 *
 * <p>운영 프로파일의 INFO 문턱은 설정 파일의 내용, Boot 가 클래스패스에서 그 파일을 고르는지, 이 테스트 프로파일의 로거 컨텍스트에
 * 문턱이 남지 않았는지로 본다 (sp-docs/plan/phase2-auth-member.md M-19·M-21, M-18 — AU-26 의 (g)). 문턱이 실제로 줄을 막는지는 이
 * JVM 의 컨텍스트로 재지 않는다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LogbackSpringConfigTest {

	private static final String SQL_EXCEPTION_HELPER = "org.hibernate.engine.jdbc.spi.SqlExceptionHelper";

	/** {@code V2__seed_admin_profile.sql} 의 프로필 (sp-docs/requirements/member.md §10.1). */
	private static final Long SEED_ACCOUNT_ID = 1L;

	/** H2 의 UNIQUE 위반에 그 로거가 남기는 WARN 줄. */
	private static final String H2_UNIQUE_WARN = "SQL Error: 23505, SQLState: 23505";

	/** H2 의 열 폭 위반에 그 로거가 남기는 WARN 줄. */
	private static final String H2_VALUE_TOO_LONG_WARN = "SQL Error: 22001, SQLState: 22001";

	/** 「그 요청이 남긴 줄」 에서 빼는 SQL·바인드 로거 (M-17 의 검증 표). */
	private static final List<String> SQL_AND_BIND_LOGGERS = List.of("org.hibernate.SQL", "org.hibernate.orm.jdbc.bind");

	/** 운영 블록에 거는 INFO 문턱의 클래스 (sp-docs/conventions.md §8.2). */
	private static final String THRESHOLD_FILTER = "com.example.member.global.config.InfoThresholdLogFilter";

	/** 프로파일을 가리지 않는 UNIQUE 충돌의 필터 클래스 (sp-docs/conventions.md §8.1). */
	private static final String UNIQUE_CONFLICT_FILTER = "com.example.member.global.config.ExpectedUniqueConflictLogFilter";

	/** 설정 파일이 포함하는 Boot 의 리소스 (sp-docs/tech-stack.md §4.8). */
	private static final List<String> INCLUDED_RESOURCES = List.of(
			"org/springframework/boot/logging/logback/defaults.xml",
			"org/springframework/boot/logging/logback/console-appender.xml");

	@DynamicPropertySource
	static void jwtPublicKey(DynamicPropertyRegistry registry) {
		TestTokenFactory.registerPublicKeyLocation(registry);
	}

	@Autowired
	private MockMvc mockMvc;

	/** 사전 검사에 끼워넣기를 거는 자리다. 대역 밖에서는 실제 빈에 위임한다. 스텁은 테스트가 끝나면 지워진다. */
	@MockitoSpyBean
	private MemberRepository memberRepository;

	/** 위 스파이를 주입받은 쪽이다. 요청으로 낼 수 없는 입력(열 폭 위반)을 넣는 자리다. */
	@Autowired
	private MemberService memberService;

	/**
	 * <b>끼워넣는 쪽의 커넥션이다.</b> {@code DataSourceUtils} 를 거치지 않고 풀에서 직접 받는다 — 이 스레드에 묶인 요청의
	 * 트랜잭션에 참여하면 끼운 행이 요청과 함께 롤백되어, 요청이 밟을 것이 다른 요청이 커밋한 행이 아니게 된다.
	 */
	@Autowired
	private DataSource dataSource;

	private final ListAppender<ILoggingEvent> 받은_줄 = new ListAppender<>();

	private Logger sqlExceptionHelper;

	@BeforeEach
	void 로거에_받는_쪽을_단다() {
		this.sqlExceptionHelper = (Logger) LoggerFactory.getLogger(SQL_EXCEPTION_HELPER);
		this.받은_줄.start();
		this.sqlExceptionHelper.addAppender(this.받은_줄);
	}

	/**
	 * <b>seed 행은 남긴다.</b> H2 는 테스트 클래스 사이에 공유되므로
	 * ({@code DB_CLOSE_DELAY=-1}, sp-docs/tech-stack.md §5.3) 여기서 지우면
	 * {@link com.example.member.member.AdminProfileSeedTest} 가 자기와 무관한 이유로 깨진다.
	 */
	@AfterEach
	void 정리() {
		this.sqlExceptionHelper.detachAppender(this.받은_줄);
		this.받은_줄.stop();
		this.memberRepository.deleteAll(this.memberRepository.findAll().stream()
				.filter(profile -> !SEED_ACCOUNT_ID.equals(profile.getAccountId()))
				.toList());
	}

	/**
	 * 검증 표 <b>「프로필 등록 — 사전 검사를 지난 뒤 타인이 그 닉네임을 쥔다」</b>. 내 {@code accountId} 는 겹치지 않으므로 밟히는
	 * 것은 {@code uk_member_nickname} 이고, 응답은 M-05 의 기대 그대로 409 {@code M003} 이다 (sp-docs/api-contract.md §2.3).
	 */
	@Test
	@DisplayName("프로필 등록의 닉네임 충돌은 409 M003 이고, 그 로거의 ERROR 없이 WARN 한 줄과 핸들러의 WARN 만 남고 닉네임이 없다")
	void 프로필_등록의_닉네임_충돌은_ERROR_를_남기지_않는다() throws Exception {
		String nickname = "regRace17";
		AtomicInteger 끼운_행 = new AtomicInteger(-1);
		willAnswer(invocation -> {
			끼운_행.set(다른_커넥션에서_넣는다(341L, nickname));
			return false;
		}).given(this.memberRepository).existsByNickname(nickname);

		보낸_요청 sent = 줄을_모으며_보낸다(등록(342L, nickname));

		assertThat(끼운_행.get()).as("끼운 행이 먼저 커밋돼야 이 요청의 INSERT 가 충돌한다").isEqualTo(1);
		sent.응답()
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("M003"));
		충돌의_로그를_본다(sent.줄(), "M003", nickname);
	}

	/**
	 * 검증 표 <b>「프로필 등록 — 사전 검사를 지난 뒤 같은 계정의 행이 다른 닉네임으로 생긴다」</b>. 같은 계정의 다른 요청이 먼저
	 * 등록한 것과 같다. 닉네임이 다르므로 밟히는 것은 {@code uk_member_account_id} 이고, 잡는 코드가 그 계정의 행을 되읽어 멱등
	 * 표대로 409 {@code M006} 을 낸다 (sp-docs/api-contract.md §3).
	 *
	 * <p><b>보고되는 제약 이름에 기대지 않는다.</b> 같은 계정·같은 본문이면 두 제약이 함께 깨지고 보고되는 이름은 하나인데, 어느
	 * 쪽인지는 보장되지 않는다({@code MemberService} 의 javadoc). 이 테스트의 단언은 이름을 보지 않는다. 다른 닉네임으로 행을 만드는
	 * 것은 이 줄이 {@code uk_member_account_id} 의 충돌만 내게 하려는 것이다 — 필터에서 그 이름을 뺀 변이가 여기서 빨개진다.
	 *
	 * <p>이 충돌이 깨는 것은 계정 id 의 UNIQUE 이므로, 닉네임과 함께 계정 id 도 어느 줄에도 없음을 본다.
	 */
	@Test
	@DisplayName("프로필 등록의 같은 계정 충돌은 409 M006 이고, 그 로거의 ERROR 없이 WARN 한 줄과 핸들러의 WARN 만 남고 닉네임·계정 id 가 없다")
	void 프로필_등록의_같은_계정_충돌은_ERROR_를_남기지_않는다() throws Exception {
		String nickname = "lateSent17";
		AtomicInteger 끼운_행 = new AtomicInteger(-1);
		willAnswer(invocation -> {
			끼운_행.set(다른_커넥션에서_넣는다(343L, "firstHeld"));
			return false;
		}).given(this.memberRepository).existsByNickname(nickname);

		보낸_요청 sent = 줄을_모으며_보낸다(등록(343L, nickname));

		assertThat(끼운_행.get()).as("끼운 행이 먼저 커밋돼야 이 요청의 INSERT 가 충돌한다").isEqualTo(1);
		sent.응답()
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("M006"));
		충돌의_로그를_본다(sent.줄(), "M006", nickname, "343");
	}

	/**
	 * 검증 표 <b>「닉네임 변경 — 사전 검사를 지난 뒤 타인이 그 닉네임을 쥔다」</b>. UPDATE 가 {@code uk_member_nickname} 에 걸리고,
	 * 응답은 M-08 의 기대 그대로 409 {@code M003} 이며 내 닉네임은 그대로다 (sp-docs/requirements/member.md §7).
	 */
	@Test
	@DisplayName("닉네임 변경의 충돌은 409 M003 이고 내 닉네임이 그대로이며, 그 로거의 ERROR 없이 WARN 한 줄과 핸들러의 WARN 만 남고 닉네임이 없다")
	void 닉네임_변경의_충돌은_ERROR_를_남기지_않는다() throws Exception {
		this.memberService.register(344L, new ProfileCreateRequest("before17"));
		String nickname = "renameR17";
		AtomicInteger 끼운_행 = new AtomicInteger(-1);
		willAnswer(invocation -> {
			끼운_행.set(다른_커넥션에서_넣는다(345L, nickname));
			return false;
		}).given(this.memberRepository).existsByNicknameAndAccountIdNot(nickname, 344L);

		보낸_요청 sent = 줄을_모으며_보낸다(닉네임_변경(344L, nickname));

		assertThat(끼운_행.get()).as("끼운 행이 먼저 커밋돼야 이 요청의 UPDATE 가 충돌한다").isEqualTo(1);
		sent.응답()
				.andExpect(status().isConflict())
				.andExpect(jsonPath("$.error.code").value("M003"));
		assertThat(this.memberRepository.findByAccountId(344L).orElseThrow().getNickname())
				.as("롤백됐으므로 옛 닉네임이 그대로다")
				.isEqualTo("before17");
		충돌의_로그를_본다(sent.줄(), "M003", nickname);
	}

	/**
	 * 검증 표 <b>「열 폭을 넘는 닉네임의 등록」</b> — 그 밖의 SQL 오류는 그 로거의 ERROR 로 남는다 (sp-docs/conventions.md §8.1 의
	 * 「그 로거의 ERROR 중 그 서비스의 제약 이름(위 표)이 든 줄만 버린다」 행). 변이 표의 「필터가 그 로거의 ERROR 를 모두
	 * 버린다」 를 이 줄이 잡는다.
	 *
	 * <p>입력은 {@code MemberServiceTest} 의 「UNIQUE 둘이 아닌 무결성 위반」 의 것이다 — {@code nickname} 은 VARCHAR(30) 이고
	 * 31자는 들어가지 않는다. 입력 검증이 2~10자로 막아 요청으로는 낼 수 없으므로 서비스를 부른다. Hibernate 를 거친다 —
	 * {@code JdbcTemplate} 은 {@code SqlExceptionHelper} 를 지나지 않는다.
	 */
	@Test
	@DisplayName("열 폭을 넘는 닉네임의 등록은 지금처럼 다시 던지고 그 로거의 ERROR 로 남는다")
	void 열_폭_위반은_ERROR_로_남는다() {
		assertThatThrownBy(() -> this.memberService.register(346L, new ProfileCreateRequest("가".repeat(31))))
				.as("잡는 코드는 그 밖의 위반을 다시 던진다 (M-05)")
				.isInstanceOf(DataIntegrityViolationException.class);

		assertThat(수준별(Level.ERROR)).as("그 밖의 SQL 오류는 ERROR 로 남는다 (§8.1)")
				.singleElement(STRING)
				.containsIgnoringCase("nickname");
		assertThat(수준별(Level.WARN)).as("WARN 줄도 그대로다").containsExactly(H2_VALUE_TOO_LONG_WARN);
	}

	/**
	 * 검증 표 <b>「루트 logger 의 appender」</b> — 콘솔만이다. Boot 의 기본 출력을 바꾸지 않는다 — {@code base.xml} 을 포함하면
	 * 파일 appender 가 함께 달린다 (sp-docs/tech-stack.md §4.8).
	 */
	@Test
	@DisplayName("루트 logger 에는 콘솔 appender 하나만 있고 수준은 INFO 다")
	void 루트에는_콘솔만_있다() {
		LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
		Logger root = context.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		List<Appender<ILoggingEvent>> appenders = new ArrayList<>();
		for (Iterator<Appender<ILoggingEvent>> it = root.iteratorForAppenders(); it.hasNext();) {
			appenders.add(it.next());
		}

		assertThat(appenders).singleElement().isInstanceOf(ConsoleAppender.class);
		assertThat(root.getLevel()).isEqualTo(Level.INFO);
	}

	/**
	 * 검증 표 <b>「{@code logback-spring.xml} 의 내용」</b> (sp-docs/plan/phase2-auth-member.md M-19·M-21 — M-18 이 지킨 AU-26 의 (e) 를
	 * 대신한다). 파일이 sp-docs/tech-stack.md §4.8 의 요건대로인지 본다 — {@code configuration} 의 {@code scan}, 포함하는 리소스, 운영
	 * 블록({@code <springProfile name="prod">})의 자리와 내용, TurboFilter, UNIQUE 충돌의 필터(sp-docs/conventions.md §8.1)의 자리다.
	 * M-17 의 「{@code <springProfile>} 이 없다」 도 이 단언이 대신한다.
	 *
	 * <p>프로파일마다 컨텍스트를 띄워 보지 않고 파일을 XML 로 읽는다 — 테스트는 한 JVM 의 로거 컨텍스트를 나눠 쓰고 Boot 는 로깅을 한
	 * 번 초기화하면 다시 하지 않아, 운영 블록이 읽히는지는 실행 순서에 달린다. 클래스 이름은 리터럴로 적고, 그 이름으로 읽은 클래스가
	 * logback 의 TurboFilter 인지도 본다 — 아니면 logback 이 그 줄을 걸지 못한다. 문턱의 판정은 {@code InfoThresholdLogFilterTest} 가
	 * 본다.
	 *
	 * <p><b>요소는 logback 이 읽는 대로 센다</b> (sp-docs/conventions.md §8.2 의 「테스트의 요건」). 이름공간 접두사를 떼고, 대소문자는
	 * 이름마다 다르다 — {@code include}·{@code springProfile} 은 logback·Boot 가 이름으로 처리 규칙을 둔 요소라 가리지 않고(logback-core 의
	 * {@code ElementSelector}), {@code turboFilter} 는 그런 규칙이 없어 로거 컨텍스트의 속성 이름으로 맞추므로 첫 글자 말고는 글자
	 * 그대로다(같은 jar 의 {@code AggregationAssessor}·{@code BeanUtil} — 2026-12-03 1.5.34 javap). 다르게 세면 문턱이 걸리지 않거나
	 * 비켜 가는 파일이 녹색으로 지나간다.
	 *
	 * <p><b>{@code scan} 은 값을 따지지 않고 없어야 한다.</b> 켜면 logback 이 바뀐 파일을 다시 읽을 때 Boot 가 아니라 자기 설정기로 읽어
	 * {@code springProfile} 을 건너뛴다 — 문턱이 빠진다 (sp-docs/tech-stack.md §4.8).
	 */
	@Test
	@DisplayName("logback-spring.xml 은 scan 없이 Boot 의 두 리소스만 포함하고, TurboFilter 는 운영 블록의 INFO 문턱과 블록 밖의 UNIQUE 충돌 필터 둘뿐이다")
	void 설정_파일은_scan_없이_두_리소스만_포함하고_두_필터만_건다() throws Exception {
		ClassPathResource file = new ClassPathResource("logback-spring.xml");
		assertThat(file.exists()).as("Boot 가 읽는 자리에 설정 파일이 있다").isTrue();
		Element configuration;
		try (InputStream in = file.getInputStream()) {
			configuration = DocumentBuilderFactory.newNSInstance().newDocumentBuilder().parse(in).getDocumentElement();
		}
		List<Element> includes = 요소(configuration, "include"::equalsIgnoreCase);
		List<Element> springProfiles = 요소(configuration, "springProfile"::equalsIgnoreCase);
		List<Element> turboFilters = 요소(configuration, name -> "turboFilter".equals(StringUtils.uncapitalize(name)));

		assertThat(configuration.hasAttribute("scan")).as("configuration 에 scan 이 없다").isFalse();

		assertThat(includes)
				.as("포함하는 리소스는 Boot 의 defaults.xml·console-appender.xml 둘뿐이고 resource 로 적는다")
				.extracting(include -> include.getAttribute("resource"))
				.containsExactlyInAnyOrderElementsOf(INCLUDED_RESOURCES);

		assertThat(springProfiles).as("springProfile 요소는 운영 블록 하나다").hasSize(1);
		Element 운영_블록 = springProfiles.get(0);
		assertThat(운영_블록.getAttribute("name")).as("그 블록은 운영 프로파일의 것이다").isEqualTo("prod");
		assertThat(운영_블록.getParentNode())
				.as("운영 블록은 설정의 바로 아래에 있다 — 다른 요소 안이면 문턱이 걸리지 않을 수 있다")
				.isSameAs(configuration);
		assertThat(자식_요소(운영_블록)).as("운영 블록의 자식 요소는 turboFilter 하나다").singleElement().isIn(turboFilters);

		assertThat(turboFilters)
				.as("TurboFilter 는 운영 블록의 INFO 문턱과, 블록 밖 — 설정의 바로 아래 — 의 UNIQUE 충돌 필터 둘뿐이다 (§8.1·§8.2)")
				.extracting(filter -> filter.getAttribute("class"), Element::getParentNode)
				.containsExactlyInAnyOrder(
						tuple(THRESHOLD_FILTER, 운영_블록),
						tuple(UNIQUE_CONFLICT_FILTER, configuration));
		ClassLoader loader = getClass().getClassLoader();
		assertThat(ClassUtils.isPresent(THRESHOLD_FILTER, loader)).as("INFO 문턱으로 적은 이름의 클래스가 있다").isTrue();
		assertThat(TurboFilter.class).as("그 이름으로 읽은 클래스는 logback 의 TurboFilter 다")
				.isAssignableFrom(ClassUtils.resolveClassName(THRESHOLD_FILTER, loader));
	}

	/**
	 * 검증 표 <b>「클래스패스의 로그 설정 파일」</b> (sp-docs/plan/phase2-auth-member.md M-21, sp-docs/tech-stack.md §4.8). 위 단언은
	 * 클래스패스의 {@code logback-spring.xml} 하나를 읽고 포함하는 리소스는 이름만 본다 — 그것이 Boot 와 logback 이 읽는 파일인지는
	 * 클래스패스에 무엇이 더 있는지에 달렸다. Boot 는 정해진 이름을 차례로 찾아 처음 있는 파일 하나만 읽고, 같은 경로가 둘이면 클래스패스의
	 * 앞엣것이 읽힌다. main·test 의 리소스와 의존성을 함께 본다.
	 *
	 * <p>먼저 고르는 이름은 Boot 가 찾는 차례대로 적었다(spring-boot 3.5.16 의 {@code LogbackLoggingSystem}·{@code AbstractLoggingSystem}
	 * — 2026-12-04 javap). {@code .groovy} 도 Boot 는 XML 로 읽는다.
	 */
	@Test
	@DisplayName("클래스패스에서 Boot 가 고르는 로그 설정 파일은 logback-spring.xml 하나이고, 포함하는 Boot 의 두 리소스도 저마다 하나다")
	void 클래스패스에서_Boot_가_고르는_설정_파일은_하나다() {
		ClassLoader loader = getClass().getClassLoader();
		List<String> 먼저_고르는_이름 = List.of(
				"logback-test.groovy", "logback-test.xml", "logback.groovy", "logback.xml",
				"logback-test-spring.groovy", "logback-test-spring.xml", "logback-spring.groovy");

		assertThat(먼저_고르는_이름.stream().flatMap(loader::resources))
				.as("Boot 가 logback-spring.xml 보다 먼저 고르는 파일이 없다")
				.isEmpty();
		assertThat(loader.resources("logback-spring.xml")).as("logback-spring.xml 은 하나다").hasSize(1);
		for (String resource : INCLUDED_RESOURCES) {
			assertThat(loader.resources(resource)).as("포함하는 Boot 의 %s 은 하나다", resource).hasSize(1);
		}
	}

	/**
	 * 검증 표 <b>「테스트 프로파일의 「남지 않음」 단언」</b> (sp-docs/plan/phase2-auth-member.md M-18 — AU-26 의 (g),
	 * sp-docs/conventions.md §8.2 의 「테스트의 요건」). 테스트는 한 JVM 의 로거 컨텍스트를 나눠 쓰고 Boot 는 로깅을 한 번 초기화하면
	 * 다시 하지 않는다 — 운영 프로파일의 컨텍스트가 먼저 로깅을 초기화하면 운영 블록의 문턱이 공유 컨텍스트에 남아, 이 클래스와
	 * {@code GlobalExceptionHandlerTest} 처럼 수준을 TRACE 로 낮춰 줄을 잡는 테스트의 받는 쪽이 빈다. 그 테스트들은 줄과 값이 없다는
	 * 것을 단언하므로 문턱이 남아도 녹색이다 — 그러면 M-17 의 변이 「잡는 코드가 충돌을 닉네임과 함께 로그로 남긴다(수준을 낮춰 다시
	 * 남기는 것 포함)」 가 녹색으로 산다. 그래서 공유 컨텍스트에 문턱이 없고, TRACE 로 둔 로거의 지어낸 DEBUG·TRACE 줄이 실제로
	 * 잡히는 것을 본다.
	 *
	 * <p>문턱이 남지 않게 하는 것은 운영 프로파일로 띄우는 테스트({@code ProdProfileTest}·
	 * {@code LoggingStartupGuardRegistrationTest})가 끝날 때 하는 일이다 — 이 단언은 그것을 하지 않는다. 받는 쪽만 단 지어낸 로거를
	 * 쓰고 부모로 넘기지 않아, 그 줄이 콘솔에 나가지 않는다.
	 */
	@Test
	@DisplayName("테스트 프로파일의 로거 컨텍스트에는 INFO 문턱이 없고, TRACE 로 둔 로거의 DEBUG·TRACE 줄이 잡힌다")
	void 테스트_프로파일에는_INFO_문턱이_남지_않는다() {
		LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
		assertThat(context.getTurboFilterList())
				.as("공유 로거 컨텍스트에 운영 블록의 문턱이 없다")
				.noneMatch(InfoThresholdLogFilter.class::isInstance);

		Logger probe = context.getLogger(LogbackSpringConfigTest.class.getName() + ".threshold-probe");
		ListAppender<ILoggingEvent> 잡은_줄 = new ListAppender<>();
		잡은_줄.start();
		Level original = probe.getLevel();
		boolean additive = probe.isAdditive();
		probe.setLevel(Level.TRACE);
		probe.setAdditive(false);
		probe.addAppender(잡은_줄);
		try {
			probe.debug("m18-made-up-debug");
			probe.trace("m18-made-up-trace");
		} finally {
			probe.detachAppender(잡은_줄);
			probe.setAdditive(additive);
			probe.setLevel(original);
			잡은_줄.stop();
		}

		assertThat(잡은_줄.list)
				.as("TRACE 로 둔 로거의 DEBUG·TRACE 줄이 잡힌다")
				.extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
				.containsExactly(tuple(Level.DEBUG, "m18-made-up-debug"), tuple(Level.TRACE, "m18-made-up-trace"));
	}

	// --- 도우미 ---

	/**
	 * 실제 충돌 한 건의 로그 단언 — 검증 표의 「그 로거의 ERROR 0, WARN 한 줄」 과 「그 요청이 남긴 줄」.
	 *
	 * <p><b>그 요청이 남긴 줄을 모두 본다</b> (sp-docs/conventions.md §8.1 의 「버린다」 행 — 잡는 코드가 줄을 더하지 않고, 수준을
	 * 낮춰 다시 남기지 않는다). SQL·바인드 로거를 빼면 그 로거의 WARN 과 핸들러의 업무 예외 WARN 뿐이고, 어느 줄에도 그 값이 없다.
	 *
	 * <p>단언을 모아 낸다 — 하나가 깨져도 나머지의 결과가 함께 나와, 고치기 전과 변이의 빨강이 어느 단언의 것인지 보인다.
	 *
	 * @param 없어야_할_값 그 충돌의 값 — 요청한 닉네임, 계정 id 의 충돌이면 그 계정 id 도
	 */
	private void 충돌의_로그를_본다(List<ILoggingEvent> 그_요청의_줄, String code, String... 없어야_할_값) {
		SoftAssertions.assertSoftly(softly -> {
			softly.assertThat(수준별(Level.ERROR))
					.as("코드가 잡아 정본의 응답으로 바꾼 충돌은 그 로거의 ERROR 가 아니다 (§8.1)")
					.isEmpty();
			softly.assertThat(수준별(Level.WARN))
					.as("충돌의 흔적인 WARN 한 줄은 남는다 (§8.1)")
					.containsExactly(H2_UNIQUE_WARN);
			softly.assertThat(그_요청의_줄)
					.as("그 요청이 남긴 줄은 그 WARN 과 핸들러의 업무 예외 WARN 뿐이다 (§8.1, §6.1)")
					.extracting(ILoggingEvent::getLoggerName, ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
					.containsExactly(
							tuple(SQL_EXCEPTION_HELPER, Level.WARN, H2_UNIQUE_WARN),
							tuple(GlobalExceptionHandler.class.getName(), Level.WARN, "business exception: " + code));
			for (String value : 없어야_할_값) {
				softly.assertThat(그_요청의_줄).extracting(LogbackSpringConfigTest::줄의_전부)
						.as("어느 줄에도 %s 가 없다 — 예외가 실렸으면 그 원인 사슬의 메시지까지 본다", value)
						.allSatisfy(line -> assertThat(line).doesNotContainIgnoringCase(value));
			}
		});
	}

	/**
	 * 요청을 보내고, 그 요청이 이 스레드에 남긴 줄을 모은다 — SQL·바인드 로거의 줄은 뺀다. 루트 logger 에 받는 쪽을 달아 모으고,
	 * 수준을 낮춰 남긴 줄도 모이게 앱 패키지의 수준을 이 요청 동안 {@code TRACE} 로 둔다.
	 */
	private 보낸_요청 줄을_모으며_보낸다(MockHttpServletRequestBuilder request) throws Exception {
		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		Logger app = (Logger) LoggerFactory.getLogger("com.example.member");
		ListAppender<ILoggingEvent> 모든_줄 = new ListAppender<>();
		모든_줄.start();
		Level original = app.getLevel();
		app.setLevel(Level.TRACE);
		root.addAppender(모든_줄);
		ResultActions response;
		try {
			response = this.mockMvc.perform(request);
		} finally {
			root.detachAppender(모든_줄);
			app.setLevel(original);
			모든_줄.stop();
		}
		String thread = Thread.currentThread().getName();
		return new 보낸_요청(response, 모든_줄.list.stream()
				.filter(event -> thread.equals(event.getThreadName()))
				.filter(event -> !SQL_AND_BIND_LOGGERS.contains(event.getLoggerName()))
				.toList());
	}

	/** 요청의 응답과, 그 요청이 이 스레드에 남긴 줄(SQL·바인드 로거 제외). */
	private record 보낸_요청(ResultActions 응답, List<ILoggingEvent> 줄) {
	}

	/** 그 로거가 이 테스트의 스레드에서 남긴, 그 수준의 줄. */
	private List<String> 수준별(Level level) {
		String thread = Thread.currentThread().getName();
		return this.받은_줄.list.stream()
				.filter(event -> thread.equals(event.getThreadName()))
				.filter(event -> event.getLevel() == level)
				.map(ILoggingEvent::getFormattedMessage)
				.toList();
	}

	/** 줄의 문면과, 예외가 실렸으면 그 원인 사슬의 메시지. */
	private static String 줄의_전부(ILoggingEvent event) {
		StringBuilder text = new StringBuilder(event.getFormattedMessage());
		for (IThrowableProxy proxy = event.getThrowableProxy(); proxy != null; proxy = proxy.getCause()) {
			text.append('\n').append(proxy.getClassName()).append(": ").append(proxy.getMessage());
		}
		return text.toString();
	}

	private static MockHttpServletRequestBuilder 등록(long accountId, String nickname) {
		return post("/api/v1/members")
				.header(HttpHeaders.AUTHORIZATION, bearer(accountId))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"nickname\": \"" + nickname + "\"}");
	}

	private static MockHttpServletRequestBuilder 닉네임_변경(long accountId, String nickname) {
		return patch("/api/v1/members/me")
				.header(HttpHeaders.AUTHORIZATION, bearer(accountId))
				.contentType(MediaType.APPLICATION_JSON)
				.content("{\"nickname\": \"" + nickname + "\"}");
	}

	private static String bearer(long accountId) {
		return "Bearer " + TestTokenFactory.accessToken(accountId, "USER");
	}

	/**
	 * {@code root} 아래의 요소 가운데 이름이 {@code name} 에 맞는 것. 이름은 logback 처럼 이름공간 접두사를 뗀 것으로 본다. 대소문자를
	 * 가리는지는 이름마다 달라 부르는 쪽이 정한다.
	 */
	private static List<Element> 요소(Element root, Predicate<String> name) {
		NodeList nodes = root.getElementsByTagName("*");
		List<Element> found = new ArrayList<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			Element element = (Element) nodes.item(i);
			if (name.test(element.getLocalName())) {
				found.add(element);
			}
		}
		return found;
	}

	/** {@code parent} 의 바로 아래 요소. 주석과 공백은 요소가 아니다. */
	private static List<Element> 자식_요소(Element parent) {
		NodeList nodes = parent.getChildNodes();
		List<Element> found = new ArrayList<>();
		for (int i = 0; i < nodes.getLength(); i++) {
			if (nodes.item(i) instanceof Element element) {
				found.add(element);
			}
		}
		return found;
	}

	/**
	 * 활성 프로필 행을 <b>다른 커넥션에서</b> 커밋하고 영향 행 수를 돌려준다 — 다른 요청이 먼저 그 행을 만든 것과 같다. 행 수를
	 * 버리지 않는다 — 0행이면 밟을 제약이 없어 아래 단언들이 반증 불가능해진다 (sp-docs/process/review-policy.md §4.1).
	 *
	 * <p>짝이 되는 운영 코드는 {@code MemberService.register} 의 {@code saveAndFlush} 다 — 그 INSERT 와 같은 컬럼을 채운다
	 * ({@code created_at}·{@code updated_at} 은 운영에서는 {@code @EnableJpaAuditing} 이 채운다).
	 */
	private int 다른_커넥션에서_넣는다(long accountId, String nickname) {
		try (Connection connection = this.dataSource.getConnection();
				PreparedStatement statement = connection.prepareStatement(
						"insert into member (account_id, nickname, deleted, created_at, updated_at) "
								+ "values (?, ?, ?, ?, ?)")) {
			LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
			statement.setLong(1, accountId);
			statement.setString(2, nickname);
			statement.setBoolean(3, false);
			statement.setObject(4, now);
			statement.setObject(5, now);
			return statement.executeUpdate();
		}
		catch (SQLException e) {
			throw new IllegalStateException("끼운 행이 커밋되지 않았다 — 이 측정은 충돌을 볼 수 없다", e);
		}
	}

}
