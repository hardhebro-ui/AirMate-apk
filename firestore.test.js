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
  // Alice opts in with bounded expiresAt -> Bob can read
  await assertSucceeds(
    aliceDb.collection("userAvailability").doc(ALICE_UID).update({
      optedIn: true,
      durationMinutes: 60,
      expiresAt: new Date(Date.now() + 60 * 60 * 1000),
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

const CHARLIE_UID = "charlie_uid_03";

test("Unauthenticated users cannot create meetup requests or event RSVPs", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const now = new Date(Date.now() - 2000);
  await assertFails(
    unauthDb.collection("meetings").doc("m_unauth").set({
      requesterId: ALICE_UID,
      hostId: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      targetType: "ACTIVITY",
      targetId: "act_1",
      title: "Coffee?",
      status: "PENDING",
      message: "Hi!",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    unauthDb.collection("events").doc("evt_1").collection("attendees").doc(ALICE_UID).set({
      eventId: "evt_1",
      userId: ALICE_UID,
      displayName: "Alice",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Meetup requests enforce strict host accept/decline and requester cancel rules", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Self-request denied
  await assertFails(
    aliceDb.collection("meetings").doc("m_self").set({
      requesterId: ALICE_UID,
      hostId: ALICE_UID,
      participantUids: [ALICE_UID, ALICE_UID],
      targetType: "PERSON",
      targetId: ALICE_UID,
      title: "Self meetup",
      status: "PENDING",
      message: "Nope",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Seed the OPEN activity referenced by m_ab_1
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("activities").doc("act_coffee").set({
      creatorId: BOB_UID,
      creatorName: "Bob",
      title: "Coffee partner",
      description: "Quick coffee chat",
      activityType: "COFFEE",
      category: "Social",
      areaLabel: "Downtown",
      coarseLat: 28.61,
      coarseLng: 77.21,
      status: "OPEN",
      neededCount: 1,
      acceptedCount: 0,
      timeLabel: "Today 5pm",
      createdAt: now,
      updatedAt: now,
    });
  });

  // Alice creates a valid PENDING request to Bob
  await assertSucceeds(
    aliceDb.collection("meetings").doc("m_ab_1").set({
      requesterId: ALICE_UID,
      hostId: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      targetType: "ACTIVITY",
      targetId: "act_coffee",
      title: "Coffee partner",
      status: "PENDING",
      message: "Free around 5pm?",
      requesterName: "Alice",
      hostName: "Bob",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Requester (Alice) cannot accept or decline her own request
  await assertFails(
    aliceDb.collection("meetings").doc("m_ab_1").update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    aliceDb.collection("meetings").doc("m_ab_1").update({
      status: "DECLINED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Non-host third party (Charlie) cannot accept or decline
  await assertFails(
    charlieDb.collection("meetings").doc("m_ab_1").update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    charlieDb.collection("meetings").doc("m_ab_1").update({
      status: "DECLINED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Host (Bob) can accept valid PENDING request
  await assertSucceeds(
    bobDb.collection("meetings").doc("m_ab_1").update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Host cannot decline after ACCEPTED
  await assertFails(
    bobDb.collection("meetings").doc("m_ab_1").update({
      status: "DECLINED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Requester (Alice) can cancel her own active request
  await assertSucceeds(
    aliceDb.collection("meetings").doc("m_ab_1").update({
      status: "CANCELLED",
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Separate request for host decline test
  await assertSucceeds(
    aliceDb.collection("meetings").doc("m_ab_2").set({
      requesterId: ALICE_UID,
      hostId: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      targetType: "PERSON",
      targetId: BOB_UID,
      title: "Walk",
      status: "PENDING",
      message: "Evening walk?",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    bobDb.collection("meetings").doc("m_ab_2").update({
      status: "DECLINED",
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Event RSVP enforces approval-required status, open active events, and host-only management", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Open public event with requiresApproval = true
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_approval").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Rooftop Dinner",
      description: "Curated group dinner.",
      category: "FOOD",
      areaLabel: "SoMa",
      coarseLat: 37.78,
      coarseLng: -122.4,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 10,
      scheduledLabel: "Fri 7 PM",
      requiresApproval: true,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Cancelled event
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_cancelled").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Cancelled Picnic",
      description: "Rained out.",
      category: "COFFEE",
      areaLabel: "Park",
      coarseLat: 37.77,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 10,
      scheduledLabel: "Sun 1 PM",
      requiresApproval: false,
      status: "CANCELLED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot self-approve on requiresApproval event
  await assertFails(
    bobDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_approval",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot join cancelled event
  await assertFails(
    bobDb.collection("events").doc("evt_cancelled").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_cancelled",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob submits valid REQUESTED RSVP
  await assertSucceeds(
    bobDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_approval",
      userId: BOB_UID,
      displayName: "Bob",
      status: "REQUESTED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob cannot approve his own REQUESTED RSVP
  await assertFails(
    bobDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).update({
      status: "APPROVED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Charlie cannot modify Bob's attendee record
  await assertFails(
    charlieDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).update({
      status: "APPROVED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    charlieDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).delete()
  );

  // Host (Alice) approves Bob
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_approval").collection("attendees").doc(BOB_UID).update({
      status: "APPROVED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Bob cannot mutate authoritative attendeeCount on event
  await assertFails(
    bobDb.collection("events").doc("evt_approval").update({
      attendeeCount: 2,
      updatedAt: new Date(Date.now() - 200),
    })
  );

  // Non-host can query approved attendees only
  await assertSucceeds(
    charlieDb.collection("events").doc("evt_approval").collection("attendees").where("status", "==", "APPROVED").get()
  );
  await assertFails(
    charlieDb.collection("events").doc("evt_approval").collection("attendees").get()
  );
});

test("Verified friendship gate blocks direct client friendship creation and updates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 2000);
  await assertFails(
    aliceDb.collection("friendships").doc("fr_1").set({
      requesterId: ALICE_UID,
      recipientId: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );
});

// --- Build 03B Security Rules Tests ---

function makeValidBase64(byteLen) {
  return Buffer.alloc(byteLen, 0x42).toString("base64");
}

test("Profile images enforce owner-only writes, discoverable reads, JPEG MIME, and 150KB/512px limits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  const sampleB64 = makeValidBase64(120);

  // Seed non-discoverable publicProfile for Alice
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      username: "alice_img",
      bio: "Hello",
      areaLabel: "SF",
      discoverable: false,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Owner can upload valid compressed JPEG profile image
  await assertSucceeds(
    aliceDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: sampleB64,
      mimeType: "image/jpeg",
      byteSize: 120,
      width: 512,
      height: 512,
      updatedAt: now,
    })
  );

  // Bulk list scraping denied
  await assertFails(bobDb.collection("profileImages").get());

  // Non-discoverable profile image cannot be read by Bob
  await assertFails(bobDb.collection("profileImages").doc(ALICE_UID).get());

  // Flip discoverable=true -> Bob can read
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      discoverable: true,
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(bobDb.collection("profileImages").doc(ALICE_UID).get());

  // Non-owner cannot overwrite or delete Alice's profile image
  await assertFails(
    bobDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: sampleB64,
      mimeType: "image/jpeg",
      byteSize: 120,
      width: 256,
      height: 256,
      updatedAt: now,
    })
  );
  await assertFails(bobDb.collection("profileImages").doc(ALICE_UID).delete());

  // Oversized byteSize (> 150 KB) rejected
  const overBytes = 153601;
  await assertFails(
    aliceDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: makeValidBase64(overBytes),
      mimeType: "image/jpeg",
      byteSize: overBytes,
      width: 512,
      height: 512,
      updatedAt: now,
    })
  );

  // Oversized dimensions (> 512 px) and wrong MIME rejected
  await assertFails(
    aliceDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: sampleB64,
      mimeType: "image/jpeg",
      byteSize: 120,
      width: 513,
      height: 512,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: sampleB64,
      mimeType: "image/png",
      byteSize: 120,
      width: 512,
      height: 512,
      updatedAt: now,
    })
  );

  // Spoofed byteSize vs actual base64 length rejected
  await assertFails(
    aliceDb.collection("profileImages").doc(ALICE_UID).set({
      uid: ALICE_UID,
      imageBase64: makeValidBase64(600),
      mimeType: "image/jpeg",
      byteSize: 120,
      width: 512,
      height: 512,
      updatedAt: now,
    })
  );

  // Owner can delete own profile image
  await assertSucceeds(aliceDb.collection("profileImages").doc(ALICE_UID).delete());
});

test("Event banners enforce host-only writes, access gating, JPEG MIME, and 300KB/1200x600 limits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 5000);
  const bannerB64 = makeValidBase64(240);

  // Public event with extended Build 03B fields
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_pub_banner").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Sunset Rooftop Jam",
      description: "Live acoustic session.",
      category: "MUSIC",
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 25,
      scheduledLabel: "Sat, 6:00 PM",
      startTimeMillis: Date.now() + 86400000,
      endTimeMillis: Date.now() + 93600000,
      venueLabel: "Skyline Terrace",
      contributionDetails: "BYOB or snacks",
      rules: "Respect neighbors",
      hasBanner: true,
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Non-host cannot write banner
  await assertFails(
    bobDb.collection("eventBanners").doc("evt_pub_banner").set({
      eventId: "evt_pub_banner",
      hostId: BOB_UID,
      imageBase64: bannerB64,
      mimeType: "image/jpeg",
      byteSize: 240,
      width: 1200,
      height: 600,
      updatedAt: now,
    })
  );

  // Host uploads valid banner
  await assertSucceeds(
    aliceDb.collection("eventBanners").doc("evt_pub_banner").set({
      eventId: "evt_pub_banner",
      hostId: ALICE_UID,
      imageBase64: bannerB64,
      mimeType: "image/jpeg",
      byteSize: 240,
      width: 1200,
      height: 600,
      updatedAt: now,
    })
  );

  // Public event banner readable by signed-in user; list denied
  await assertSucceeds(bobDb.collection("eventBanners").doc("evt_pub_banner").get());
  await assertFails(bobDb.collection("eventBanners").get());

  // Oversized banner (> 300 KB) and invalid dimensions rejected
  const overBanner = 307201;
  await assertFails(
    aliceDb.collection("eventBanners").doc("evt_pub_banner").set({
      eventId: "evt_pub_banner",
      hostId: ALICE_UID,
      imageBase64: makeValidBase64(overBanner),
      mimeType: "image/jpeg",
      byteSize: overBanner,
      width: 1200,
      height: 600,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("eventBanners").doc("evt_pub_banner").set({
      eventId: "evt_pub_banner",
      hostId: ALICE_UID,
      imageBase64: bannerB64,
      mimeType: "image/jpeg",
      byteSize: 240,
      width: 1201,
      height: 600,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("eventBanners").doc("evt_pub_banner").set({
      eventId: "evt_pub_banner",
      hostId: ALICE_UID,
      imageBase64: bannerB64,
      mimeType: "image/jpeg",
      byteSize: 240,
      width: 800,
      height: 601,
      updatedAt: now,
    })
  );

  // Non-host cannot delete banner; host can
  await assertFails(bobDb.collection("eventBanners").doc("evt_pub_banner").delete());
  await assertSucceeds(aliceDb.collection("eventBanners").doc("evt_pub_banner").delete());
});

test("Private events, invitations, banners, and RSVP access are strictly enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 5000);
  const bannerB64 = makeValidBase64(180);

  await assertSucceeds(
    aliceDb.collection("events").doc("evt_priv").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Private Birthday Dinner",
      description: "Invite-only dinner.",
      category: "BIRTHDAY",
      areaLabel: "SoMa",
      coarseLat: 37.78,
      coarseLng: -122.4,
      visibility: "PRIVATE",
      attendeeCount: 1,
      maxAttendees: 12,
      scheduledLabel: "Fri 8 PM",
      hasBanner: true,
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("eventBanners").doc("evt_priv").set({
      eventId: "evt_priv",
      hostId: ALICE_UID,
      imageBase64: bannerB64,
      mimeType: "image/jpeg",
      byteSize: 180,
      width: 800,
      height: 400,
      updatedAt: now,
    })
  );

  // Private event & banner hidden from uninvited Bob & Charlie
  await assertFails(bobDb.collection("events").doc("evt_priv").get());
  await assertFails(bobDb.collection("eventBanners").doc("evt_priv").get());
  await assertFails(charlieDb.collection("events").doc("evt_priv").get());

  // Uninvited Bob cannot RSVP to private event
  await assertFails(
    bobDb.collection("events").doc("evt_priv").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_priv",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Host cannot self-invite
  await assertFails(
    aliceDb.collection("eventInvitations").doc(`evt_priv_${ALICE_UID}`).set({
      eventId: "evt_priv",
      eventTitle: "Private Birthday Dinner",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: ALICE_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Non-host (Bob) cannot send invitation
  await assertFails(
    bobDb.collection("eventInvitations").doc(`evt_priv_${CHARLIE_UID}`).set({
      eventId: "evt_priv",
      eventTitle: "Private Birthday Dinner",
      hostId: BOB_UID,
      hostName: "Bob",
      inviteeId: CHARLIE_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Host (Alice) invites Bob
  const invId = `evt_priv_${BOB_UID}`;
  await assertSucceeds(
    aliceDb.collection("eventInvitations").doc(invId).set({
      eventId: "evt_priv",
      eventTitle: "Private Birthday Dinner",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: BOB_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Invited Bob can read private event & banner and list his own invitations
  await assertSucceeds(bobDb.collection("events").doc("evt_priv").get());
  await assertSucceeds(bobDb.collection("eventBanners").doc("evt_priv").get());
  await assertSucceeds(bobDb.collection("eventInvitations").where("inviteeId", "==", BOB_UID).get());

  // Third party Charlie cannot read Bob's invitation or accept it
  await assertFails(charlieDb.collection("eventInvitations").doc(invId).get());
  await assertFails(
    charlieDb.collection("eventInvitations").doc(invId).update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Host cannot accept on Bob's behalf
  await assertFails(
    aliceDb.collection("eventInvitations").doc(invId).update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Before accepting invitation, Bob cannot RSVP yet
  await assertFails(
    bobDb.collection("events").doc("evt_priv").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_priv",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob accepts invitation -> now RSVP succeeds
  await assertSucceeds(
    bobDb.collection("eventInvitations").doc(invId).update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertSucceeds(
    bobDb.collection("events").doc("evt_priv").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_priv",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Host can edit event details and cancel; cancelling blocks new RSVPs while preserving doc
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_priv").update({
      title: "Updated Birthday Dinner",
      status: "CANCELLED",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(aliceDb.collection("events").doc("evt_priv").get());

  // Host invites Charlie -> rejected because event is CANCELLED
  await assertFails(
    aliceDb.collection("eventInvitations").doc(`evt_priv_${CHARLIE_UID}`).set({
      eventId: "evt_priv",
      eventTitle: "Updated Birthday Dinner",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: CHARLIE_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Non-host cannot revoke invitation; host can
  await assertFails(bobDb.collection("eventInvitations").doc(invId).delete());
  await assertSucceeds(aliceDb.collection("eventInvitations").doc(invId).delete());
});

test("Event comments are text-only, role-gated to host and approved attendees, and support host moderation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 5000);

  // Private event + invite Bob + approve Bob
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_mem").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Coffee Walk Memories",
      description: "Share text memories here.",
      category: "COFFEE",
      areaLabel: "Park",
      coarseLat: 37.77,
      coarseLng: -122.43,
      visibility: "PRIVATE",
      attendeeCount: 1,
      maxAttendees: 10,
      scheduledLabel: "Sun 10 AM",
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("eventInvitations").doc(`evt_mem_${BOB_UID}`).set({
      eventId: "evt_mem",
      eventTitle: "Coffee Walk Memories",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: BOB_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    bobDb.collection("eventInvitations").doc(`evt_mem_${BOB_UID}`).update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 3000),
    })
  );
  await assertSucceeds(
    bobDb.collection("events").doc("evt_mem").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_mem",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Host posts comment
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_mem").collection("comments").doc("c_alice").set({
      eventId: "evt_mem",
      authorId: ALICE_UID,
      authorName: "Alice",
      text: "Great morning walk, everyone!",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Approved attendee Bob posts comment
  await assertSucceeds(
    bobDb.collection("events").doc("evt_mem").collection("comments").doc("c_bob").set({
      eventId: "evt_mem",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Best espresso spot in the city.",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Smuggled image/Base64 field rejected
  await assertFails(
    bobDb.collection("events").doc("evt_mem").collection("comments").doc("c_bad").set({
      eventId: "evt_mem",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Trying to upload photo",
      imageBase64: makeValidBase64(30),
      createdAt: now,
      updatedAt: now,
    })
  );

  // Uninvited Charlie cannot read or write comments on private event
  await assertFails(charlieDb.collection("events").doc("evt_mem").collection("comments").get());
  await assertFails(
    charlieDb.collection("events").doc("evt_mem").collection("comments").doc("c_charlie").set({
      eventId: "evt_mem",
      authorId: CHARLIE_UID,
      authorName: "Charlie",
      text: "Sneaking in",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob can edit own comment, cannot edit Alice's comment
  await assertSucceeds(
    bobDb.collection("events").doc("evt_mem").collection("comments").doc("c_bob").update({
      text: "Best espresso spot ever!",
      updatedAt: new Date(Date.now() - 1000),
    })
  );
  await assertFails(
    bobDb.collection("events").doc("evt_mem").collection("comments").doc("c_alice").update({
      text: "Tampered",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Host (Alice) can moderate/delete Bob's comment; Bob cannot delete Alice's comment
  await assertFails(
    bobDb.collection("events").doc("evt_mem").collection("comments").doc("c_alice").delete()
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_mem").collection("comments").doc("c_bob").delete()
  );
});

test("Feed posts allow TEXT creation only and block new PHOTO/VIDEO media posts", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb.collection("posts").doc("post_text_1").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice_air",
      caption: "Anyone up for board games tonight?",
      mediaType: "TEXT",
      locationLabel: "Mission",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(
    aliceDb.collection("posts").doc("post_photo_1").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice_air",
      caption: "Photo blocked",
      mediaType: "PHOTO",
      mediaUrl: "https://example.com/pic.jpg",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertFails(
    aliceDb.collection("posts").doc("post_video_1").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice_air",
      caption: "Video blocked",
      mediaType: "VIDEO",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );
});
test("Build 03A: Available Now enforces bounded expiresAt (<= 240m) and denies expired get", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 1000);

  // Over 4 hours denied
  await assertFails(
    aliceDb.collection("userAvailability").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      optedIn: true,
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      mood: "Coffee",
      note: "Too long",
      durationMinutes: 240,
      expiresAt: new Date(Date.now() + 300 * 60 * 1000),
      updatedAt: now,
    })
  );

  // Opt-in missing expiresAt denied
  await assertFails(
    aliceDb.collection("userAvailability").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      optedIn: true,
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      mood: "Coffee",
      note: "No expiry",
      updatedAt: now,
    })
  );

  // Valid 60 min opt-in succeeds
  await assertSucceeds(
    aliceDb.collection("userAvailability").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      optedIn: true,
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      mood: "Coffee",
      note: "Free for coffee",
      durationMinutes: 60,
      expiresAt: new Date(Date.now() + 60 * 60 * 1000),
      updatedAt: now,
    })
  );
  await assertSucceeds(bobDb.collection("userAvailability").doc(ALICE_UID).get());

  // Seed already-expired record -> Bob denied get, Alice can still read own
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("userAvailability").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      optedIn: true,
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      mood: "Coffee",
      note: "Expired",
      durationMinutes: 30,
      expiresAt: new Date(Date.now() - 60 * 1000),
      updatedAt: now,
    });
  });
  await assertFails(bobDb.collection("userAvailability").doc(ALICE_UID).get());
  await assertSucceeds(aliceDb.collection("userAvailability").doc(ALICE_UID).get());
});

test("Build 03A: atomic event join/leave attendeeCount, forged count denial, full/ended/completed guards", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 3000);

  // Event with capacity 2 (host starts at 1)
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_cap").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Tiny Coffee Table",
      description: "Only 1 guest seat",
      category: "COFFEE",
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 2,
      scheduledLabel: "Tonight",
      endTimeMillis: Date.now() + 2 * 60 * 60 * 1000,
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Forged standalone attendeeCount update without attendee doc write denied
  await assertFails(
    bobDb.collection("events").doc("evt_cap").update({
      attendeeCount: 2,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Atomic join by Bob (attendee doc + attendeeCount 1 -> 2) succeeds
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const evRef = bobDb.collection("events").doc("evt_cap");
      const attRef = evRef.collection("attendees").doc(BOB_UID);
      const evSnap = await tx.get(evRef);
      tx.set(attRef, {
        eventId: "evt_cap",
        userId: BOB_UID,
        displayName: "Bob",
        status: "APPROVED",
        createdAt: now,
        updatedAt: now,
      });
      tx.update(evRef, {
        attendeeCount: evSnap.data().attendeeCount + 1,
        updatedAt: new Date(Date.now() - 1000),
      });
    })
  );

  // Charlie cannot join now that event is full (2/2)
  await assertFails(
    charlieDb.collection("events").doc("evt_cap").collection("attendees").doc(CHARLIE_UID).set({
      eventId: "evt_cap",
      userId: CHARLIE_UID,
      displayName: "Charlie",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Atomic leave by Bob (delete attendee doc + attendeeCount 2 -> 1) succeeds
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const evRef = bobDb.collection("events").doc("evt_cap");
      const attRef = evRef.collection("attendees").doc(BOB_UID);
      const evSnap = await tx.get(evRef);
      tx.delete(attRef);
      tx.update(evRef, {
        attendeeCount: evSnap.data().attendeeCount - 1,
        updatedAt: new Date(Date.now() - 500),
      });
    })
  );

  // Host marks event COMPLETED -> Charlie cannot join
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_cap").update({
      status: "COMPLETED",
      updatedAt: new Date(Date.now() - 200),
    })
  );
  await assertFails(
    charlieDb.collection("events").doc("evt_cap").collection("attendees").doc(CHARLIE_UID).set({
      eventId: "evt_cap",
      userId: CHARLIE_UID,
      displayName: "Charlie",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Already-ended active event denies join
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("events").doc("evt_ended").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Past Walk",
      description: "Already finished",
      category: "SPORTS",
      areaLabel: "Park",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 5,
      scheduledLabel: "Yesterday",
      endTimeMillis: Date.now() - 60_000,
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    });
  });
  await assertFails(
    charlieDb.collection("events").doc("evt_ended").collection("attendees").doc(CHARLIE_UID).set({
      eventId: "evt_ended",
      userId: CHARLIE_UID,
      displayName: "Charlie",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Build 03A: meetup mutual completion atomically unlocks verified friendship and blocks forging/duplicates", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 4000);
  const sortedIds = [ALICE_UID, BOB_UID].sort();
  const friendshipId = `${sortedIds[0]}_${sortedIds[1]}`;
  const meetingId = "mr_mutual_01";

  // Seed activity for meetup
  await assertSucceeds(
    aliceDb.collection("activities").doc("act_mutual").set({
      creatorId: ALICE_UID,
      creatorName: "Alice",
      title: "Espresso Catchup",
      description: "Need 1 coffee partner",
      activityType: "Coffee partner",
      category: "COFFEE",
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      status: "OPEN",
      neededCount: 1,
      acceptedCount: 0,
      timeLabel: "Now",
      expiresAt: new Date(Date.now() + 3600_000),
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob requests meetup with Alice
  await assertSucceeds(
    bobDb.collection("meetings").doc(meetingId).set({
      requesterId: BOB_UID,
      hostId: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      targetType: "ACTIVITY",
      targetId: "act_mutual",
      title: "Espresso Catchup",
      status: "PENDING",
      message: "On my way!",
      requesterName: "Bob",
      hostName: "Alice",
      requesterConfirmedCompleted: false,
      hostConfirmedCompleted: false,
      expiresAt: new Date(Date.now() + 3600_000),
      createdAt: now,
      updatedAt: now,
    })
  );

  // Cannot create friendship while PENDING
  await assertFails(
    bobDb.collection("friendships").doc(friendshipId).set({
      requesterId: BOB_UID,
      recipientId: ALICE_UID,
      participantUids: sortedIds,
      status: "VERIFIED",
      sourceMeetingId: meetingId,
      verifiedAt: now,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Host (Alice) accepts meetup and updates activity capacity atomically
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      tx.update(aliceDb.collection("activities").doc("act_mutual"), {
        acceptedCount: 1,
        status: "FILLED",
        updatedAt: new Date(Date.now() - 3000),
      });
      tx.update(aliceDb.collection("meetings").doc(meetingId), {
        status: "ACCEPTED",
        updatedAt: new Date(Date.now() - 3000),
      });
    })
  );

  // Cannot skip directly ACCEPTED -> COMPLETED
  await assertFails(
    aliceDb.collection("meetings").doc(meetingId).update({
      status: "COMPLETED",
      requesterConfirmedCompleted: true,
      hostConfirmedCompleted: true,
      completedAt: new Date(Date.now() - 2500),
      updatedAt: new Date(Date.now() - 2500),
    })
  );

  // Move to IN_PROGRESS
  await assertSucceeds(
    bobDb.collection("meetings").doc(meetingId).update({
      status: "IN_PROGRESS",
      updatedAt: new Date(Date.now() - 2000),
    })
  );

  // Bob CANNOT spoof Alice's confirmation flag
  await assertFails(
    bobDb.collection("meetings").doc(meetingId).update({
      hostConfirmedCompleted: true,
      hostConfirmedAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    })
  );

  // Outsider Charlie cannot confirm
  await assertFails(
    charlieDb.collection("meetings").doc(meetingId).update({
      requesterConfirmedCompleted: true,
      requesterConfirmedAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    })
  );

  // Bob confirms first (stays IN_PROGRESS)
  await assertSucceeds(
    bobDb.collection("meetings").doc(meetingId).update({
      requesterConfirmedCompleted: true,
      requesterConfirmedAt: new Date(Date.now() - 1500),
      updatedAt: new Date(Date.now() - 1500),
    })
  );

  // Single confirmation MUST NOT unlock friendship
  await assertFails(
    bobDb.collection("friendships").doc(friendshipId).set({
      requesterId: BOB_UID,
      recipientId: ALICE_UID,
      participantUids: sortedIds,
      status: "VERIFIED",
      sourceMeetingId: meetingId,
      verifiedAt: new Date(Date.now() - 1200),
      createdAt: new Date(Date.now() - 1200),
      updatedAt: new Date(Date.now() - 1200),
    })
  );

  // Alice confirms second AND atomically creates verified friendship
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 500);
      tx.update(aliceDb.collection("meetings").doc(meetingId), {
        hostConfirmedCompleted: true,
        hostConfirmedAt: ts,
        status: "COMPLETED",
        completedAt: ts,
        updatedAt: ts,
      });
      tx.set(aliceDb.collection("friendships").doc(friendshipId), {
        requesterId: BOB_UID,
        recipientId: ALICE_UID,
        participantUids: sortedIds,
        status: "VERIFIED",
        sourceMeetingId: meetingId,
        requesterName: "Bob",
        recipientName: "Alice",
        verifiedAt: ts,
        createdAt: ts,
        updatedAt: ts,
      });
    })
  );

  // Completed meeting is locked against further edits; friendship is immutable
  await assertFails(
    aliceDb.collection("meetings").doc(meetingId).update({
      status: "CANCELLED",
      updatedAt: new Date(),
    })
  );
  await assertFails(
    aliceDb.collection("friendships").doc(friendshipId).update({
      requesterName: "Tampered",
    })
  );
  await assertFails(
    aliceDb.collection("friendships").doc(friendshipId).delete()
  );
  await assertSucceeds(bobDb.collection("friendships").doc(friendshipId).get());
  await assertFails(charlieDb.collection("friendships").doc(friendshipId).get());
});

test("Build 03A: owner-scoped blockedUsers blocks meetings, event joins, invitations, and stays private", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  // Alice blocks Bob
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blockedUsers").doc(BOB_UID).set({
      blockerId: ALICE_UID,
      blockedUserId: BOB_UID,
      blockedDisplayName: "Bob",
      reason: "Safety test",
      createdAt: now,
    })
  );

  // Bob cannot read Alice's block list or delete his block
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("blockedUsers").doc(BOB_UID).get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("blockedUsers").doc(BOB_UID).delete()
  );

  // Blocked Bob cannot send meetup request to Alice
  await assertFails(
    bobDb.collection("meetings").doc("mr_blocked_1").set({
      requesterId: BOB_UID,
      hostId: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      targetType: "PERSON",
      targetId: ALICE_UID,
      title: "Blocked hi",
      status: "PENDING",
      message: "Should fail",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Alice creates a public event -> blocked Bob cannot join or be invited
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_block_test").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Block Check Event",
      description: "Testing blocks",
      category: "COFFEE",
      areaLabel: "Mission",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 5,
      scheduledLabel: "Tonight",
      requiresApproval: false,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    bobDb.collection("events").doc("evt_block_test").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_block_test",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("eventInvitations").doc(`evt_block_test_${BOB_UID}`).set({
      eventId: "evt_block_test",
      eventTitle: "Block Check Event",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: BOB_UID,
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Build 03A: expired pending meetup can transition to EXPIRED but not ACCEPTED", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("meetings").doc("mr_exp_1").set({
      requesterId: BOB_UID,
      hostId: ALICE_UID,
      participantUids: [BOB_UID, ALICE_UID],
      targetType: "PERSON",
      targetId: ALICE_UID,
      title: "Late Coffee",
      status: "PENDING",
      message: "Past window",
      requesterConfirmedCompleted: false,
      hostConfirmedCompleted: false,
      expiresAt: new Date(Date.now() - 60_000),
      createdAt: now,
      updatedAt: now,
    });
  });

  // Cannot accept expired meetup
  await assertFails(
    aliceDb.collection("meetings").doc("mr_exp_1").update({
      status: "ACCEPTED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Can mark expired meetup as EXPIRED
  await assertSucceeds(
    bobDb.collection("meetings").doc("mr_exp_1").update({
      status: "EXPIRED",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});
