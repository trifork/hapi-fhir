package ca.uhn.fhir.rest.server.method;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.model.TestFhirResource;
import ca.uhn.fhir.rest.annotation.Metadata;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.RequestTypeEnum;
import ca.uhn.fhir.rest.api.server.IRestfulServer;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.ApacheProxyAddressStrategy;
import ca.uhn.fhir.rest.server.servlet.ServletRequestDetails;
import com.google.common.collect.Lists;
import jakarta.servlet.http.HttpServletRequest;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.instance.model.api.IBaseResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;

import java.lang.reflect.Method;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
public class ConformanceMethodBindingTest {

	@Mock(answer = Answers.RETURNS_DEEP_STUBS)
	protected ServletRequestDetails mySrd;
	@Mock(answer = Answers.RETURNS_DEEP_STUBS)
	private FhirContext myFhirContext;
	private ConformanceMethodBinding conformanceMethodBinding;

	@BeforeEach
	public void setUp() {
	}

	private <T> T init(T theCapabilityStatementProvider) throws NoSuchMethodException {
		T provider = spy(theCapabilityStatementProvider);
		Method method = provider.getClass().getDeclaredMethod("getServerConformance", HttpServletRequest.class, RequestDetails.class);
		conformanceMethodBinding = new ConformanceMethodBinding(method, myFhirContext, provider);
		return provider;
	}

	@Test
	public void invokeServerCached() throws NoSuchMethodException {
		TestResourceProvider provider = init(new TestResourceProvider());

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());
		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());
	}

	@ParameterizedTest
	@CsvSource({
		"X-Forwarded-For, 192.0.2.1, 192.0.2.2, false",
		"X-Forwarded-Host, first.example, second.example, true",
		"X-Forwarded-Proto, http, https, true",
		"X-Forwarded-Port, 8080, 8443, true",
		"X-Forwarded-Prefix, /first, /second, true"
	})
	void invokeServerCached_variesByResolvedServerBase(String theHeader, String theFirstValue, String theSecondValue,
		boolean theBaseChanges)
		throws NoSuchMethodException {
		TestResourceProvider provider = init(new TestResourceProvider());
		IRestfulServer<?> server = mock(IRestfulServer.class);
		MockHttpServletRequest firstRequest = new MockHttpServletRequest("GET", "/metadata");
		firstRequest.addHeader(theHeader, theFirstValue);
		ServletRequestDetails firstRequestDetails = new ServletRequestDetails();
		firstRequestDetails.setServletRequest(firstRequest);
		MockHttpServletRequest secondRequest = new MockHttpServletRequest("GET", "/metadata");
		secondRequest.addHeader(theHeader, theSecondValue);
		ServletRequestDetails secondRequestDetails = new ServletRequestDetails();
		secondRequestDetails.setServletRequest(secondRequest);
		ApacheProxyAddressStrategy addressStrategy = ApacheProxyAddressStrategy.forHttp();
		firstRequestDetails.setFhirServerBase(addressStrategy.determineServerBase(null, firstRequest));
		secondRequestDetails.setFhirServerBase(addressStrategy.determineServerBase(null, secondRequest));

		try {
			IBaseResource firstResponse = conformanceMethodBinding.invokeServer(server, firstRequestDetails,
				new Object[]{firstRequest, firstRequestDetails}).getResources(0, 1).get(0);
			IBaseResource secondResponse = conformanceMethodBinding.invokeServer(server, secondRequestDetails,
				new Object[]{secondRequest, secondRequestDetails}).getResources(0, 1).get(0);

			if (theBaseChanges) {
				assertThat(secondResponse).isNotSameAs(firstResponse);
			} else {
				assertThat(secondResponse).isSameAs(firstResponse);
			}
			IBaseResource repeatedResponse = conformanceMethodBinding.invokeServer(server, secondRequestDetails,
				new Object[]{secondRequest, secondRequestDetails}).getResources(0, 1).get(0);
			assertThat(repeatedResponse).isSameAs(secondResponse);
			verify(provider, times(theBaseChanges ? 2 : 1)).getServerConformance(any(), any());

			// Explicitly bypass the cache to confirm that the provider can generate a fresh instance.
			secondRequest.addHeader(Constants.HEADER_CACHE_CONTROL, Constants.CACHE_CONTROL_NO_CACHE);
			IBaseResource uncachedResponse = conformanceMethodBinding.invokeServer(server, secondRequestDetails,
				new Object[]{secondRequest, secondRequestDetails}).getResources(0, 1).get(0);

			assertThat(uncachedResponse).isNotSameAs(secondResponse);
			verify(provider, times(theBaseChanges ? 3 : 2)).getServerConformance(any(), any());
		} finally {
			conformanceMethodBinding.close();
		}
	}

	@Test
	public void invokeServerCacheExpires() throws NoSuchMethodException {
		TestResourceProviderSmallCache provider = init(new TestResourceProviderSmallCache());

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());

		sleepAtLeast(20);

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});

		verify(provider, timeout(10000).times(2)).getServerConformance(any(), any());
	}

	@Test
	public void invokeServerCacheDisabled() throws NoSuchMethodException {
		TestResourceProviderNoCache provider = init(new TestResourceProviderNoCache());

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(2)).getServerConformance(any(), any());
	}

	@Test
	public void invokeServerCacheDisabledInSuperclass() throws NoSuchMethodException {
		TestResourceProviderNoCache2 provider = init(new TestResourceProviderNoCache2());

		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());

		// We currently don't scan the annotation on the superclass...Perhaps we should
		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), mySrd, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());
	}

	@Test
	public void invokeServerNotCached_ClientControlled() throws NoSuchMethodException {
		TestResourceProvider provider = init(new TestResourceProvider());

		RequestDetails requestDetails = mySrd;
		when(requestDetails.getHeaders(Constants.HEADER_CACHE_CONTROL)).thenReturn(Lists.newArrayList(Constants.CACHE_CONTROL_NO_CACHE));
		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), requestDetails, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(1)).getServerConformance(any(), any());
		conformanceMethodBinding.invokeServer(mock(IRestfulServer.class, RETURNS_DEEP_STUBS), requestDetails, new Object[]{mock(HttpServletRequest.class), mock(RequestDetails.class)});
		verify(provider, times(2)).getServerConformance(any(), any());
	}


	@ParameterizedTest
	@EnumSource(
		value = RequestTypeEnum.class,
		names = {"GET", "HEAD"})
	public void invokeServer_metadata(RequestTypeEnum requestTypeEnum) throws NoSuchMethodException {
		init(new TestResourceProvider());

		RequestDetails requestDetails = mySrd;
		when(requestDetails.getOperation()).thenReturn("metadata");
		when(requestDetails.getRequestType()).thenReturn(requestTypeEnum);
		assertEquals(conformanceMethodBinding.incomingServerRequestMatchesMethod(requestDetails), MethodMatchEnum.EXACT);

	}

	@SuppressWarnings("unused")
	static class TestResourceProvider {

		@Metadata
		public IBaseConformance getServerConformance(HttpServletRequest theRequest, RequestDetails theRequestDetails) {

			return new TestBaseConformance();
		}
	}

	@SuppressWarnings("unused")
	static class TestResourceProviderSmallCache {

		@Metadata(cacheMillis = 10)
		public IBaseConformance getServerConformance(HttpServletRequest theRequest, RequestDetails theRequestDetails) {

			return new TestBaseConformance();
		}
	}

	@SuppressWarnings("unused")
	static class TestResourceProviderNoCache {

		@Metadata(cacheMillis = 0)
		public IBaseConformance getServerConformance(HttpServletRequest theRequest, RequestDetails theRequestDetails) {

			return new TestBaseConformance();
		}

	}

	@SuppressWarnings("unused")
	static class TestResourceProviderNoCache2 extends TestResourceProviderNoCache {

		// No @Metadata
		@Override
		public IBaseConformance getServerConformance(HttpServletRequest theRequest, RequestDetails theRequestDetails) {
			return new TestBaseConformance();
		}

	}

	private static class TestBaseConformance extends TestFhirResource implements IBaseConformance {

	}

	private static void sleepAtLeast(long theMillis) {
		long start = System.currentTimeMillis();
		while (System.currentTimeMillis() <= start + theMillis) {
			try {
				long timeSinceStarted = System.currentTimeMillis() - start;
				long timeToSleep = Math.max(0, theMillis - timeSinceStarted);
				Thread.sleep(timeToSleep);
			} catch (InterruptedException theE) {
				// ignore
			}
		}
	}

}
