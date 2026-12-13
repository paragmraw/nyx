import { defineRailway, github, postgres, preserve, project, service } from "railway/iac";

const REGION = "asia-southeast1-eqsg3a";

export default defineRailway(() => {
  const Postgres = postgres("Postgres", {
    region: REGION,
    volume: {
      sizeMB: 5000,
      region: REGION,
      alerts: { usage: { "100": {}, "80": {}, "95": {} } },
      allowOnlineResize: true,
    },
  });
  Postgres.networking = { privateNetworkEndpoint: "postgres" };

  const nyx = service("nyx", {
    // Railway deploys backend/ from main after the repository is connected.
    // checkSuites is off while the historical Android CI run is red; turn it on
    // after the next green commit to make Railway wait for GitHub Actions.
    source: github("paragmraw/nyx", {
      branch: "main",
      rootDirectory: "backend",
      checkSuites: false,
    }),
    build: {
      builder: "DOCKERFILE",
      buildEnvironment: "V3",
      dockerfilePath: "Dockerfile",
      watchPatterns: ["backend/**"],
    },
    deploy: {
      // /health (readiness) exists on the currently deployed commit. Switch this
      // to /health/live after the commit containing the DB-free liveness route is
      // pushed; /health/live is preferred because a DB blip cannot fail a rollout.
      healthcheckPath: "/health",
      healthcheckTimeout: 300,
      preDeployCommand: ["python -m alembic upgrade head"],
      preDeployTimeoutSeconds: 300,
      sleepApplication: true,
      restartPolicyType: "ON_FAILURE",
      restartPolicyMaxRetries: 10,
      drainingSeconds: 20,
      overlapSeconds: 10,
      // Railway "Replica Limits": cap each replica at 1 vCPU / 1 GiB. This bounds
      // cost without changing the one-replica baseline; raise both values if the
      // sync workload ever needs more headroom.
      limitOverride: { containers: { cpu: 1, memoryBytes: 1_073_741_824 } },
    },
    replicas: { [REGION]: 1 },
    env: {
      ACCESS_TOKEN_MINUTES: preserve(),
      DATABASE_URL: Postgres.env.DATABASE_URL,
      ENVIRONMENT: preserve(),
      GOOGLE_CLIENT_IDS: preserve(),
      JWT_ALGORITHM: preserve(),
      JWT_SECRET: preserve(),
      LOG_LEVEL: preserve(),
      MAX_REQUEST_BYTES: preserve(),
      REFRESH_TOKEN_DAYS: preserve(),
      // The existing Railway-generated domain targets port 8080; make the
      // container's listening port explicit instead of relying on injection.
      PORT: "8080",

      // Serverless: no idle PostgreSQL pool keeping the container awake.
      DATABASE_POOL_MODE: "null",
      // Cross-replica WebSocket fan-out over LISTEN/NOTIFY; the listener is lazy
      // and closes when the last local socket disconnects, so idle still sleeps.
      REALTIME_MODE: "postgres",
      REALTIME_CHANNEL: "nyx_realtime",
    },
    networking: {
      privateNetworkEndpoint: "nyx",
      // This is the existing public Railway-generated domain. It must stay in the
      // IaC or a future apply would detach the live endpoint; it is not a secret.
      // The full origin used by CI lives in the NYX_API_ORIGIN GitHub secret.
      serviceDomains: {
        "daycraft-production-9067a4c5.up.railway.app": { port: 8080 },
      },
    },
  });

  return project("nyx", {
    resources: [Postgres, nyx],
  });
});
