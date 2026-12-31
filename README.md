# tweenly-job-service

Part of [Tweenly](https://github.com/Compile-Machines/tweenly-aiws). Accounts, plans, API keys and jobs: Spring Boot 4 and Java 17. It splits a video into chunks, sends them to [tweenly-engine](https://github.com/Compile-Machines/tweenly-engine), follows the progress and asks media-service to join them. Database: `jobs_db`.

## Run it

You need Java 17, Maven, a PostgreSQL database, media-service and the engine, started with the same `ENGINE_KEY` and able to read the same `FILE_ROOT` folder.

Put your settings in `env.properties` (git ignores it):

```properties
DB_URL=jdbc:postgresql://HOST/jobs_db?user=USER&password=PASSWORD&sslmode=require
FILE_ROOT=/data
ENGINE_KEY=choose-one
```

```sh
mvn spring-boot:run
mvn test
```

Never use the database of the live site: when it starts, it marks every unfinished video as failed. The other settings are in `src/main/resources/application.properties`.

It trusts whoever calls it, so only the BFF may reach it. Never open its port to the internet.

## A chunk

The gRPC call `Engine.RunChunk` at `ENGINE_GRPC_TARGET`, with the metadata `x-engine-key`. The answer is a stream: `progress`, then `done`, `error` or `cancelled`. Ending the call stops the chunk. A chunk that fails is tried once more, then the job fails. While the engine restarts, job-service waits up to a minute for it.

## gRPC

It calls the engine and media-service over gRPC. `src/main/proto` has copies of their contracts: change them in the service that owns them first, then copy them here. `mvn` makes the Java classes.

## Job lifecycle

```mermaid
stateDiagram-v2
    [*] --> QUEUED
    QUEUED --> PROCESSING: first chunk starts
    PROCESSING --> MERGING: all chunks done
    MERGING --> COMPLETED: merge done
    PROCESSING --> FAILED
    MERGING --> FAILED
    QUEUED --> CANCELLED
    PROCESSING --> CANCELLED
    COMPLETED --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

`QUEUED` only means "waiting for a free engine thread". Progress 0-95% is the chunks, the last 5% is the merge.

All guests and free accounts together have one more daily limit, and above a storage limit (`STORAGE_LIMIT_GB`, 0 = none) the oldest files are removed. Both are changed on `/admin`.

API videos are removed 24 hours after they were made. They keep counting for the daily limit, also when they are deleted earlier.

## Licence

[AGPL-3.0](LICENSE). Copyright 2026 Jiano Freo. You may use, change and host it, also commercially. If you change it and let other people use it over a network, you must offer them your source code.
