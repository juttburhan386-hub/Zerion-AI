const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_zerion_123";
const BOB_UID = "bob_zerion_456";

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

test("Unauthenticated users cannot read or write any Zerion AI path", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const past = new Date(Date.now() - 2000);
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("conversations").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1").set({
      userId: ALICE_UID,
      title: "Hello",
      lastMessagePreview: "Hi",
      messageCount: 1,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences").get());
});

test("Owner can create, update, list, and delete conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const updated = new Date(Date.now() - 1000);

  const convRef = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1");
  await assertSucceeds(
    convRef.set({
      userId: ALICE_UID,
      title: "Kotlin Coroutines Help",
      lastMessagePreview: "Explain structured concurrency",
      messageCount: 1,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Rename action
  await assertSucceeds(
    convRef.update({
      title: "Structured Concurrency Guide",
      updatedAt: updated,
    })
  );

  // Update preview & message count action
  await assertSucceeds(
    convRef.update({
      lastMessagePreview: "Here is how CoroutineScope works...",
      messageCount: 2,
      updatedAt: updated,
    })
  );

  // Empty/non-empty list query succeeds for owner
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").get()
  );

  // Create user message & model message
  const msg1Ref = convRef.collection("messages").doc("msg_1");
  await assertSucceeds(
    msg1Ref.set({
      userId: ALICE_UID,
      conversationId: "conv_1",
      role: "user",
      text: "Explain structured concurrency",
      hasImage: false,
      createdAt: created,
    })
  );

  const msg2Ref = convRef.collection("messages").doc("msg_2");
  await assertSucceeds(
    msg2Ref.set({
      userId: ALICE_UID,
      conversationId: "conv_1",
      role: "model",
      text: "Structured concurrency ties coroutine lifetimes to a scope.",
      hasImage: false,
      modelUsed: "gemini-4-hydrogen",
      createdAt: updated,
    })
  );

  // Update model message text (e.g., regenerate)
  await assertSucceeds(
    msg2Ref.update({
      text: "Updated explanation of structured concurrency.",
      modelUsed: "gemini-3.5-flash-lite",
    })
  );

  // Delete message & conversation
  await assertSucceeds(msg2Ref.delete());
  await assertSucceeds(convRef.delete());
});

test("Cross-user access is strictly denied", async () => {
  const past = new Date(Date.now() - 5000);
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("users").doc(BOB_UID).collection("conversations").doc("bob_conv").set({
      userId: BOB_UID,
      title: "Bob Private Chat",
      lastMessagePreview: "Secret",
      messageCount: 1,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("users").doc(BOB_UID).collection("profile").doc("account").set({
      userId: BOB_UID,
      displayName: "Bob",
      email: "bob@example.com",
      createdAt: past,
      updatedAt: past,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("conversations").doc("bob_conv").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("conversations").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("conversations").doc("bob_conv").delete());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("profile").doc("account").get());
});

test("Schema validation rejects extra fields, future timestamps, bad roles, and immutable mutations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 5000);
  const future = new Date(Date.now() + 60000);

  // Reject extra @DocumentId 'id' field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("bad_1").set({
      id: "bad_1",
      userId: ALICE_UID,
      title: "Bad",
      lastMessagePreview: "",
      messageCount: 0,
      createdAt: past,
      updatedAt: past,
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("bad_2").set({
      userId: ALICE_UID,
      title: "Future",
      lastMessagePreview: "",
      messageCount: 0,
      createdAt: future,
      updatedAt: future,
    })
  );

  // Reject invalid role on message
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_valid")
      .collection("messages").doc("m_bad").set({
        userId: ALICE_UID,
        conversationId: "conv_valid",
        role: "system",
        text: "Spoofed role",
        hasImage: false,
        createdAt: past,
      })
  );

  // Valid create followed by invalid createdAt mutation
  const convRef = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_imm");
  await assertSucceeds(
    convRef.set({
      userId: ALICE_UID,
      title: "Immutable Test",
      lastMessagePreview: "",
      messageCount: 0,
      createdAt: past,
      updatedAt: past,
    })
  );
  await assertFails(
    convRef.update({
      createdAt: new Date(Date.now() - 1000),
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("User settings and profile validation works properly", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 2000);

  const settingsRef = aliceDb.collection("users").doc(ALICE_UID).collection("settings").doc("preferences");
  await assertSucceeds(
    settingsRef.set({
      userId: ALICE_UID,
      themeMode: "DARK",
      language: "ROMAN_URDU",
      textSize: "NORMAL",
      voiceEnabled: true,
      speechRate: 1.0,
      voicePitch: 1.0,
      saveHistory: true,
      updatedAt: past,
    })
  );

  await assertSucceeds(
    settingsRef.update({
      themeMode: "LIGHT",
      speechRate: 1.25,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject out-of-range speechRate
  await assertFails(
    settingsRef.update({
      speechRate: 4.0,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  const profileRef = aliceDb.collection("users").doc(ALICE_UID).collection("profile").doc("account");
  await assertSucceeds(
    profileRef.set({
      userId: ALICE_UID,
      displayName: "Alice",
      email: "alice@example.com",
      createdAt: past,
      updatedAt: past,
    })
  );
});
