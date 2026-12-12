const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_pilot_1";
const BOB_UID = "bob_pilot_2";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user: cannot read or write any PhonePilot collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 1000);

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("routines").get());
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("commands").get());

  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Intruder",
      voiceReadback: false,
      autoExecuteIntents: true,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("UserProfile: owner create, partial updates, and validation bounds", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);

  // Valid create without optional photoUrl (omitted via filterValues in Kotlin)
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alex",
      voiceReadback: false,
      autoExecuteIntents: true,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid partial toggle update
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      voiceReadback: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject ghost field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject createdAt mutation
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Future",
      voiceReadback: false,
      autoExecuteIntents: true,
      createdAt: new Date(Date.now() + 60000),
      updatedAt: created,
    })
  );
});

test("AutomationRoutine: owner CRUD, runCount update, list on empty/populated collection, and strict validation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const routinesRef = aliceDb.collection("users").doc(ALICE_UID).collection("routines");
  const created = new Date(Date.now() - 10000);

  // List on empty subcollection must succeed
  await assertSucceeds(routinesRef.get());

  // Valid create (no @DocumentId `id` field)
  await assertSucceeds(
    routinesRef.doc("routine_morning").set({
      userId: ALICE_UID,
      title: "Morning Brief",
      description: "Check status and set 10 min focus timer",
      iconName: "bolt",
      steps: ["Get device status", "Set a 10 minute timer"],
      pinned: true,
      runCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Valid partial update (runCount increment)
  await assertSucceeds(
    routinesRef.doc("routine_morning").update({
      runCount: 1,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Valid pin toggle
  await assertSucceeds(
    routinesRef.doc("routine_morning").update({
      pinned: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject @DocumentId `id` field injection
  await assertFails(
    routinesRef.doc("routine_bad").set({
      id: "routine_bad",
      userId: ALICE_UID,
      title: "Bad Routine",
      description: "",
      iconName: "bolt",
      steps: ["Step 1"],
      pinned: false,
      runCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject empty steps array
  await assertFails(
    routinesRef.doc("routine_empty_steps").set({
      userId: ALICE_UID,
      title: "Empty",
      description: "",
      iconName: "bolt",
      steps: [],
      pinned: false,
      runCount: 0,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Delete succeeds
  await assertSucceeds(routinesRef.doc("routine_morning").delete());
});

test("CommandLog: owner create, status validation, and cross-user isolation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = new Date(Date.now() - 5000);

  const aliceCommands = aliceDb.collection("users").doc(ALICE_UID).collection("commands");
  await assertSucceeds(aliceCommands.get());

  await assertSucceeds(
    aliceCommands.doc("cmd_1").set({
      userId: ALICE_UID,
      prompt: "Turn on flashlight and open Maps",
      aiResponse: "Flashlight turned on and opened Maps.",
      actionsExecuted: ["set_flashlight(enabled=true)", "open_maps(query=home)"],
      status: "completed",
      hasImage: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Reject invalid status enum
  await assertFails(
    aliceCommands.doc("cmd_bad_status").set({
      userId: ALICE_UID,
      prompt: "Test",
      aiResponse: "Test",
      actionsExecuted: [],
      status: "hacked",
      hasImage: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Cross-user isolation: Bob cannot read, list, write, or delete Alice's data
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("routines").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("commands").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("commands").doc("cmd_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("commands").doc("cmd_1").delete());
});
