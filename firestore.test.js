const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_01";
const BOB_UID = "bob_uid_02";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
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

test("Unauthenticated users are denied across AirMate collections", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("events").where("visibility", "==", "PUBLIC").get());
  await assertFails(unauthDb.collection("activities").where("status", "==", "OPEN").get());
  await assertFails(unauthDb.collection("userAvailability").where("optedIn", "==", true).get());
  await assertFails(unauthDb.collection("posts").where("visibility", "==", "PUBLIC").get());
});

test("Private user account enforces strict owner-only PII isolation and no @DocumentId field", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice Rivera",
      username: "alice_r",
      bio: "Coffee & trails",
      email: "alice@example.com",
      postsCount: 0,
      friendsCount: 0,
      joinedEventsCount: 0,
      hostedEventsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Cross-user read & write denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).update({ bio: "hijack" }));

  // Reject ghost field and id field
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).set({
      id: BOB_UID,
      userId: BOB_UID,
      displayName: "Bad",
      username: "baduser",
      bio: "",
      postsCount: 0,
      friendsCount: 0,
      joinedEventsCount: 0,
      hostedEventsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Valid partial update preserving createdAt
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      bio: "Coffee, rooftops & sunset trails",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Reject future timestamp tampering
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      bio: "Future tamper",
      updatedAt: new Date(Date.now() + 120000),
    })
  );
});

test("Events enforce host ownership and aligned public list query", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("events").doc("evt_101").set({
      hostId: ALICE_UID,
      hostName: "Alice Rivera",
      title: "Rooftop Coffee Social",
      description: "Golden hour drinks and conversations.",
      category: "COFFEE",
      areaLabel: "Downtown Arts District",
      coarseLat: 37.775,
      coarseLng: -122.419,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 20,
      scheduledLabel: "Sat, 5:30 PM",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Aligned query succeeds, unfiltered query fails
  await assertSucceeds(bobDb.collection("events").where("visibility", "==", "PUBLIC").get());
  await assertFails(bobDb.collection("events").get());

  // Non-host update denied
  await assertFails(
    bobDb.collection("events").doc("evt_101").update({
      title: "Tampered",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
});

test("Activities enforce creator ownership, open query filter, and closed lock", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);

  await assertSucceeds(
    aliceDb.collection("activities").doc("act_1").set({
      creatorId: ALICE_UID,
      creatorName: "Alice",
      title: "Movie partner needed",
      description: "Catching the evening indie screening.",
      activityType: "Movie partner",
      category: "MOVIES",
      areaLabel: "Marina Park",
      coarseLat: 37.78,
      coarseLng: -122.42,
      status: "OPEN",
      neededCount: 1,
      timeLabel: "Tonight 7:30 PM",
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(bobDb.collection("activities").where("status", "==", "OPEN").get());
  await assertSucceeds(
    aliceDb.collection("activities").doc("act_1").update({
      status: "CLOSED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  // Terminal state lock prevents updating CLOSED activity
  await assertFails(
    aliceDb.collection("activities").doc("act_1").update({
      status: "OPEN",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("userAvailability restricts list visibility to opted-in users or self", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  await assertSucceeds(
    aliceDb.collection("userAvailability").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      optedIn: false,
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      mood: "Coffee",
      note: "Stepping out soon",
      updatedAt: now,
    })
  );

  // Bob cannot read Alice's opted-out availability
  await assertFails(bobDb.collection("userAvailability").doc(ALICE_UID).get());
  // Aligned optedIn query succeeds
  await assertSucceeds(bobDb.collection("userAvailability").where("optedIn", "==", true).get());
  // Alice opts in -> Bob can read
  await assertSucceeds(
    aliceDb.collection("userAvailability").doc(ALICE_UID).update({
      optedIn: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(bobDb.collection("userAvailability").doc(ALICE_UID).get());
});

test("Notifications and reports remain owner-scoped", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("notifications").doc("notif_1").set({
      userId: ALICE_UID,
      type: "EVENT",
      title: "Welcome to AirMate",
      body: "Explore events near you.",
      read: false,
      createdAt: now,
    })
  );
  await assertFails(bobDb.collection("notifications").doc("notif_1").get());
  await assertSucceeds(
    aliceDb.collection("notifications").where("userId", "==", ALICE_UID).get()
  );
  await assertFails(bobDb.collection("notifications").get());
});

test("Onboarding stores private PII only in users, blocks PII in publicProfiles, and enforces unique usernames", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  // Alice reserves her username
  await assertSucceeds(
    aliceDb.collection("usernames").doc("alice_air").set({
      userId: ALICE_UID,
      updatedAt: now,
    })
  );

  // Unauthenticated cannot read username reservations; signed-in users cannot list/scrape
  await assertFails(testEnv.unauthenticatedContext().firestore().collection("usernames").doc("alice_air").get());
  await assertFails(bobDb.collection("usernames").get());

  // Bob can check availability via get, cannot overwrite or delete Alice's reservation
  await assertSucceeds(bobDb.collection("usernames").doc("alice_air").get());
  await assertFails(bobDb.collection("usernames").doc("alice_air").set({ userId: BOB_UID, updatedAt: now }));
  await assertFails(bobDb.collection("usernames").doc("alice_air").delete());

  // Invalid username format denied
  await assertFails(bobDb.collection("usernames").doc("Bad Name!").set({ userId: BOB_UID, updatedAt: now }));

  // Alice writes completed private user account with DOB and gender
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice Rivera",
      username: "alice_air",
      bio: "Exploring rooftops",
      email: "alice@example.com",
      dateOfBirth: "1996-05-14",
      city: "San Francisco",
      gender: "Female",
      interests: ["Coffee", "Events"],
      profileCompleted: true,
      postsCount: 0,
      friendsCount: 0,
      joinedEventsCount: 0,
      hostedEventsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot read Alice's private DOB/gender/email
  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());

  // Invalid DOB format rejected
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      username: "bob_ok",
      bio: "",
      dateOfBirth: "14/05/1996",
      city: "Austin",
      profileCompleted: true,
      postsCount: 0,
      friendsCount: 0,
      joinedEventsCount: 0,
      hostedEventsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Owner can check own non-existent publicProfiles doc during onboarding transaction; others cannot
  await assertSucceeds(aliceDb.collection("publicProfiles").doc(ALICE_UID).get());
  await assertFails(bobDb.collection("publicProfiles").doc(ALICE_UID).get());

  // Public profile allows city & interests, rejects private dateOfBirth/gender/email
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice Rivera",
      username: "alice_air",
      bio: "Exploring rooftops",
      areaLabel: "San Francisco",
      interests: ["Coffee", "Events"],
      discoverable: true,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    bobDb.collection("publicProfiles").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      username: "bob_ok",
      bio: "",
      areaLabel: "Austin",
      dateOfBirth: "1995-01-01",
      discoverable: true,
      createdAt: now,
      updatedAt: now,
    })
  );
});
