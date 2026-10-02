package ca.uhn.fhir.rest.server;

import ca.uhn.fhir.context.FhirContext;
import ca.uhn.fhir.rest.annotation.Metadata;
import ca.uhn.fhir.rest.api.Constants;
import ca.uhn.fhir.rest.api.server.RequestDetails;
import ca.uhn.fhir.rest.server.method.ConformanceMethodBinding;
import ca.uhn.fhir.rest.server.provider.HashMapResourceProvider;
import ca.uhn.fhir.rest.server.provider.ServerCapabilityStatementProvider;
import ca.uhn.fhir.test.utilities.server.RestfulServerExtension;
import jakarta.servlet.http.HttpServletRequest;
import org.hl7.fhir.instance.model.api.IBaseConformance;
import org.hl7.fhir.r4.model.CapabilityStatement;
import org.hl7.fhir.r4.model.Patient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

public class CapabilityStatementCacheR4Test {

	private final FhirContext myFhirContext = FhirContext.forR4Cached();

	@RegisterExtension
	protected final RestfulServerExtension myServerExtension = new RestfulServerExtension(myFhirContext)
		.registerProvider(new HashMapResourceProvider<>(myFhirContext, Patient.class))
		.withServer(t -> t.setServerConformanceProvider(new MyCapabilityStatementProvider(t)));

	@Test
	public void testCacheThreadShutsDownWhenServerShutsDown() throws Exception {
		CapabilityStatement response = myServerExtension.getFhirClient().capabilities().ofType(CapabilityStatement.class).execute();
		sleepAtLeast(20);
		CapabilityStatement response2 = myServerExtension.getFhirClient().capabilities().ofType(CapabilityStatement.class).execute();
		CapabilityStatement response3 = myServerExtension.getFhirClient().capabilities().ofType(CapabilityStatement.class).execute();
		CapabilityStatement response4 = myServerExtension.getFhirClient().capabilities().ofType(CapabilityStatement.class).execute();

		assertEquals(response.getId(), response2.getId());

		List<String> threadNames = Thread.getAllStackTraces().keySet().stream().map(t -> t.getName()).filter(t -> t.startsWith(ConformanceMethodBinding.CACHE_THREAD_PREFIX)).sorted().collect(Collectors.toList());
		assertThat(threadNames).hasSize(1);

		// Shut down the server
		myServerExtension.stopServer();

		await().until(() -> Thread.getAllStackTraces().keySet().stream()
			 .map(Thread::getName)
			 .noneMatch(t -> t.startsWith(ConformanceMethodBinding.CACHE_THREAD_PREFIX)));
	}

	@Test
	void testForwardedHostAffectsGenerationAndCachingButForwardedForDoesNot() {
		myServerExtension.getRestfulServer().setServerAddressStrategy(ApacheProxyAddressStrategy.forHttp());
		myServerExtension.getRestfulServer().getServerConformanceMethod().setCacheMillis(60_000);

		CapabilityStatement first = fetchCapabilityStatement("first.example", "192.0.2.1", true);
		CapabilityStatement second = fetchCapabilityStatement("second.example", "192.0.2.1", true);
		assertThat(first.getImplementation().getUrl()).isEqualTo("http://first.example/");
		assertThat(second.getImplementation().getUrl()).isEqualTo("http://second.example/");

		// The last cached statement belongs to second.example and must not be returned for first.example.
		CapabilityStatement changedHost = fetchCapabilityStatement("first.example", "192.0.2.1", false);
		assertThat(changedHost.getImplementation().getUrl()).isEqualTo(first.getImplementation().getUrl());
		assertThat(changedHost.getId()).isNotEqualTo(second.getId());

		CapabilityStatement changedClient = fetchCapabilityStatement("first.example", "192.0.2.2", false);
		assertThat(changedClient.getId()).isEqualTo(changedHost.getId());
		assertThat(changedClient.getImplementation().getUrl()).isEqualTo(changedHost.getImplementation().getUrl());

		CapabilityStatement regenerated = fetchCapabilityStatement("first.example", "192.0.2.2", true);
		assertThat(regenerated.getId()).isNotEqualTo(changedClient.getId());
		assertThat(regenerated.getImplementation().getUrl()).isEqualTo(changedClient.getImplementation().getUrl());

		// Ignore the ID and timestamp assigned on each generation when comparing different client addresses.
		first.setId((String) null);
		first.setDate(null);
		regenerated.setId((String) null);
		regenerated.setDate(null);
		assertThat(regenerated.equalsDeep(first)).isTrue();
	}

	private CapabilityStatement fetchCapabilityStatement(String theHost, String theClientAddress, boolean theNoCache) {
		var request = myServerExtension.getFhirClient().capabilities().ofType(CapabilityStatement.class)
			.withAdditionalHeader(Constants.HEADER_X_FORWARDED_HOST, theHost)
			.withAdditionalHeader(Constants.HEADER_X_FORWARDED_FOR, theClientAddress);
		if (theNoCache) {
			request.withAdditionalHeader(Constants.HEADER_CACHE_CONTROL, Constants.CACHE_CONTROL_NO_CACHE);
		}
		return request.execute();
	}

	private static class MyCapabilityStatementProvider extends ServerCapabilityStatementProvider {

		public MyCapabilityStatementProvider(RestfulServer theServer) {
			super(theServer);
		}

		@Override
		@Metadata(cacheMillis = 10)
		public IBaseConformance getServerConformance(HttpServletRequest theRequest, RequestDetails theRequestDetails) {
			return super.getServerConformance(theRequest, theRequestDetails);
		}
	}

	@SuppressWarnings("BusyWait")
	public static void sleepAtLeast(long theMillis) {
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
