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
    // CI is green, so Railway waits for GitHub Actions before deploying.
    source: github("paragmraw/nyx", {
      branch: "main",
      rootDirectory: "backend",
      checkSuites: true,
    }),
    build: {
      builder: "DOCKERFILE",
      buildEnvironment: "V3",
      dockerfilePath: "Dockerfile",
      watchPatterns: ["backend/**"],
    },
    deploy: {
      // DB-free liveness for Railway deploys; /health remains the DB readiness
      // probe used by CI, so a brief database blip cannot fail a rollout.
      healthcheckPath: "/health/live",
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

      // Hermes AI Assistant (Ollama deepseek-v4.1-flash). The API key lives only
      // in Railway's encrypted service variables; preserve() keeps it intact.
      OLLAMA_API_KEY: preserve(),
      OLLAMA_BASE_URL: "https://ollama.com/api",
      OLLAMA_MODEL: "deepseek-v4.1-flash",
      OLLAMA_TIMEOUT_SECONDS: "90",
    },
    networking: {
      privateNetworkEndpoint: "nyx",
      // The old Railway-generated daycraft hostname was deleted; this is now the
      // only public hostname. CI reads the full origin from NYX_API_ORIGIN.
      customDomains: {
        "nyx.parag.tech": { port: 8080 },
      },
    },
  });

  return project("nyx", {
    resources: [Postgres, nyx],
  });
});
