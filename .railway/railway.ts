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
  // Keep Postgres awake: Railway private-network TCP (postgres.railway.internal)
  // does not wake a sleeping database service.
  Postgres.deploy = {
    ...Postgres.deploy,
    sleepApplication: false,
  };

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
    },
    replicas: { [REGION]: 1 },
    env: {
      DATABASE_URL: Postgres.env.DATABASE_URL,
      JWT_SECRET: preserve(),
      // The custom domain targets port 8080; make the container's listening
      // port explicit instead of relying on the Dockerfile's default 8000.
      PORT: "8080",

      // Serverless: no idle PostgreSQL pool keeping the container awake.
      DATABASE_POOL_MODE: "null",
      // Cross-replica WebSocket fan-out over LISTEN/NOTIFY; the listener is lazy
      // and closes when the last local socket disconnects, so idle still sleeps.
      REALTIME_MODE: "postgres",

      // Hermes AI Assistant (Ollama deepseek-v4.1-flash). The API key lives only
      // in Railway's encrypted service variables; preserve() keeps it intact.
      OLLAMA_API_KEY: preserve(),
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
