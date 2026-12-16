package edu.eci.arsw.raceflow.realtime.grpc;

import edu.eci.arsw.raceflow.auth.grpc.ProfileRequest;
import edu.eci.arsw.raceflow.auth.grpc.ProfileResponse;
import edu.eci.arsw.raceflow.auth.grpc.UserProfileServiceGrpc;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.StreamObserver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exercises GrpcAuthClient against a real (in-process, no network socket) gRPC server, so this
 * proves the wire format and stub wiring work, not just that the code compiles.
 */
class GrpcAuthClientTest {

    private final List<Server> servers = new ArrayList<>();
    private final List<ManagedChannel> channels = new ArrayList<>();

    @AfterEach
    void tearDown() throws InterruptedException {
        for (ManagedChannel channel : channels) {
            channel.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
        }
        for (Server server : servers) {
            server.shutdownNow().awaitTermination(2, TimeUnit.SECONDS);
        }
    }

    private GrpcAuthClient startClientAgainst(UserProfileServiceGrpc.UserProfileServiceImplBase serviceImpl) throws Exception {
        String serverName = "grpc-auth-client-test-" + System.nanoTime();

        Server server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(serviceImpl)
                .build()
                .start();
        servers.add(server);

        ManagedChannel channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        channels.add(channel);

        return new GrpcAuthClient(channel, () -> "test-internal-token");
    }

    @Test
    void lookupProfileReturnsProfileWhenFound() throws Exception {
        GrpcAuthClient client = startClientAgainst(new UserProfileServiceGrpc.UserProfileServiceImplBase() {
            @Override
            public void getProfile(ProfileRequest request, StreamObserver<ProfileResponse> responseObserver) {
                responseObserver.onNext(ProfileResponse.newBuilder()
                        .setFound(true).setEmail(request.getEmail()).setName("Juan Perez").setSport("ciclismo")
                        .build());
                responseObserver.onCompleted();
            }
        });

        Optional<ProfileResponse> result = client.lookupProfile("juan@raceflow.dev");

        assertThat(result).isPresent();
        assertThat(result.get().getName()).isEqualTo("Juan Perez");
    }

    @Test
    void lookupProfileReturnsEmptyWhenNotFound() throws Exception {
        GrpcAuthClient client = startClientAgainst(new UserProfileServiceGrpc.UserProfileServiceImplBase() {
            @Override
            public void getProfile(ProfileRequest request, StreamObserver<ProfileResponse> responseObserver) {
                responseObserver.onNext(ProfileResponse.newBuilder().setFound(false).build());
                responseObserver.onCompleted();
            }
        });

        assertThat(client.lookupProfile("ghost@raceflow.dev")).isEmpty();
    }

    @Test
    void lookupProfileReturnsEmptyWhenServerErrors() throws Exception {
        GrpcAuthClient client = startClientAgainst(new UserProfileServiceGrpc.UserProfileServiceImplBase() {
            @Override
            public void getProfile(ProfileRequest request, StreamObserver<ProfileResponse> responseObserver) {
                responseObserver.onError(Status.UNAVAILABLE.withDescription("auth-service is down").asRuntimeException());
            }
        });

        assertThat(client.lookupProfile("juan@raceflow.dev")).isEmpty();
    }

    @Test
    void lookupProfileSendsTheInternalTokenAsBearer() throws Exception {
        List<String> seen = new ArrayList<>();
        String serverName = "grpc-auth-client-header-" + System.nanoTime();
        Server server = InProcessServerBuilder.forName(serverName)
                .directExecutor()
                .addService(io.grpc.ServerInterceptors.intercept(
                        new UserProfileServiceGrpc.UserProfileServiceImplBase() {
                            @Override
                            public void getProfile(ProfileRequest request, StreamObserver<ProfileResponse> obs) {
                                obs.onNext(ProfileResponse.newBuilder().setFound(false).build());
                                obs.onCompleted();
                            }
                        },
                        new io.grpc.ServerInterceptor() {
                            @Override
                            public <Q, R> io.grpc.ServerCall.Listener<Q> interceptCall(
                                    io.grpc.ServerCall<Q, R> call, io.grpc.Metadata headers,
                                    io.grpc.ServerCallHandler<Q, R> next) {
                                seen.add(headers.get(GrpcAuthClient.AUTHORIZATION));
                                return next.startCall(call, headers);
                            }
                        }))
                .build()
                .start();
        servers.add(server);
        ManagedChannel channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
        channels.add(channel);

        new GrpcAuthClient(channel, () -> "tok-123").lookupProfile("ana@raceflow.dev");

        assertThat(seen).containsExactly("Bearer tok-123");
    }

    @Test
    void shutdownIsNoOpForClientBuiltFromAnExternalChannel() throws Exception {
        GrpcAuthClient client = startClientAgainst(new UserProfileServiceGrpc.UserProfileServiceImplBase() {
        });

        client.shutdown(); // should not throw even though this client doesn't own the channel
    }

    @Test
    void productionConstructorBuildsAndShutsDownOwnedChannelWithoutConnecting() {
        // ManagedChannelBuilder is lazy: building it does not open a socket until the first RPC,
        // so this is safe to run without a real auth-service listening on the port.
        GrpcAuthClient client = new GrpcAuthClient("localhost", 9090,
                new edu.eci.arsw.raceflow.realtime.service.JwtService(
                        "test-only-jwt-secret-not-used-anywhere-else-0000000000"));

        client.shutdown();
    }
}
