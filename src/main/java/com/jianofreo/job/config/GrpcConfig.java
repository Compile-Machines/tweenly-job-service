package com.jianofreo.job.config;

import io.grpc.Grpc;
import io.grpc.InsecureChannelCredentials;
import io.grpc.ManagedChannel;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The connections to the engine and media-service (src/main/proto). They open at the first call and open again by
 * themselves. Not encrypted: they stay inside the private Docker network.
 */
@Configuration
public class GrpcConfig {

    @Bean(destroyMethod = "shutdownNow")
    public ManagedChannel engineChannel(AppProperties props) {
        return channel(props.engineGrpcTarget());
    }

    @Bean(destroyMethod = "shutdownNow")
    public ManagedChannel mediaChannel(AppProperties props) {
        return channel(props.mediaGrpcTarget());
    }

    private static ManagedChannel channel(String target) {
        return Grpc.newChannelBuilder(target, InsecureChannelCredentials.create()).build();
    }
}
