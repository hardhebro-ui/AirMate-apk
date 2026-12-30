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

  // Cancelled event (seeded with server-side cancelledAt)
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("events").doc("evt_cancelled").set({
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
      cancelledAt: now,
      createdAt: now,
      updatedAt: now,
    });
  });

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

  // Host can edit event details and cancel; cancelling requires server-controlled cancelledAt and blocks new RSVPs
  const firebaseCompat = require("firebase/compat/app");
  require("firebase/compat/firestore");
  await assertFails(
    aliceDb.collection("events").doc("evt_priv").update({
      title: "Updated Birthday Dinner",
      status: "CANCELLED",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_priv").update({
      title: "Updated Birthday Dinner",
      status: "CANCELLED",
      cancelledAt: firebaseCompat.firestore.FieldValue.serverTimestamp(),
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

test("Build 03E: posts update keeps posts strictly text-only (no mediaUrl or non-TEXT mediaType)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 3000);

  await assertSucceeds(
    aliceDb.collection("posts").doc("post_text_only_03e").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice",
      caption: "Hello AirMate!",
      mediaType: "TEXT",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Caption update stays text-only -> allowed
  await assertSucceeds(
    aliceDb.collection("posts").doc("post_text_only_03e").update({
      caption: "Updated text update!",
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Injecting mediaUrl on update -> rejected
  await assertFails(
    aliceDb.collection("posts").doc("post_text_only_03e").update({
      mediaUrl: "https://example.com/photo.jpg",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Flipping mediaType to PHOTO on update -> rejected
  await assertFails(
    aliceDb.collection("posts").doc("post_text_only_03e").update({
      mediaType: "PHOTO",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Build 03E: host attendee approval enforces ACTIVE event status and capacity limits", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 3000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("events").doc("evt_cap_03e").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Full Event",
      description: "Capacity check",
      category: "COFFEE",
      areaLabel: "Downtown",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 2,
      maxAttendees: 2,
      scheduledLabel: "Tonight",
      requiresApproval: true,
      status: "ACTIVE",
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("events").doc("evt_cap_03e").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_cap_03e",
      userId: BOB_UID,
      displayName: "Bob",
      status: "REQUESTED",
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("events").doc("evt_cancelled_03e").set({
      hostId: ALICE_UID,
      hostName: "Alice",
      title: "Cancelled Event",
      description: "Inactive check",
      category: "COFFEE",
      areaLabel: "Downtown",
      coarseLat: 37.76,
      coarseLng: -122.42,
      visibility: "PUBLIC",
      attendeeCount: 1,
      maxAttendees: 5,
      scheduledLabel: "Tonight",
      requiresApproval: true,
      status: "CANCELLED",
      createdAt: now,
      updatedAt: now,
    });
    await db.collection("events").doc("evt_cancelled_03e").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_cancelled_03e",
      userId: BOB_UID,
      displayName: "Bob",
      status: "REQUESTED",
      createdAt: now,
      updatedAt: now,
    });
  });

  // Approving on cancelled event -> rejected
  await assertFails(
    aliceDb.collection("events").doc("evt_cancelled_03e").collection("attendees").doc(BOB_UID).update({
      status: "APPROVED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Declining on cancelled event -> still allowed
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_cancelled_03e").collection("attendees").doc(BOB_UID).update({
      status: "DECLINED",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Approving over maxAttendees without increasing maxAttendees -> rejected
  await assertFails(
    aliceDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 500);
      tx.update(aliceDb.collection("events").doc("evt_cap_03e"), {
        attendeeCount: 3,
        updatedAt: ts,
      });
      tx.update(aliceDb.collection("events").doc("evt_cap_03e").collection("attendees").doc(BOB_UID), {
        status: "APPROVED",
        updatedAt: ts,
      });
    })
  );

  // Raising capacity and approving atomically -> allowed
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 500);
      tx.update(aliceDb.collection("events").doc("evt_cap_03e"), {
        maxAttendees: 3,
        attendeeCount: 3,
        updatedAt: ts,
      });
      tx.update(aliceDb.collection("events").doc("evt_cap_03e").collection("attendees").doc(BOB_UID), {
        status: "APPROVED",
        updatedAt: ts,
      });
    })
  );
});

// --- Build 03F Security Rules Tests: Real-Time Chat & Persistent Feed ---

test("Build 03F: canonical 1:1 conversations allow participants and block outsiders, duplicates, and spoofed lastSenderId", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 3000);
  const pair = [ALICE_UID, BOB_UID].sort();
  const dmId = `dm_${pair[0]}_${pair[1]}`;
  const reverseDmId = `dm_${pair[1]}_${pair[0]}`;

  // Non-canonical unsorted dm_ ID -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(reverseDmId).set({
      participantUids: [pair[1], pair[0]],
      title: "Bad order",
      lastMessage: "",
      lastSenderId: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Spoofed lastSenderId on create -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).set({
      participantUids: pair,
      title: "Spoofed",
      lastMessage: "Hi",
      lastSenderId: BOB_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Valid canonical 1:1 conversation create -> allowed
  await assertSucceeds(
    aliceDb.collection("conversations").doc(dmId).set({
      participantUids: pair,
      title: "Alice & Bob",
      lastMessage: "",
      lastSenderId: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Overwriting existing canonical conversation (changing createdAt) -> rejected
  await assertFails(
    bobDb.collection("conversations").doc(dmId).set({
      participantUids: pair,
      title: "Duplicate attempt",
      lastMessage: "",
      lastSenderId: BOB_UID,
      createdAt: new Date(Date.now() - 5000),
      updatedAt: now,
    })
  );

  // Both participants can read/list; outsider Charlie denied
  await assertSucceeds(aliceDb.collection("conversations").doc(dmId).get());
  await assertSucceeds(bobDb.collection("conversations").doc(dmId).get());
  await assertSucceeds(bobDb.collection("conversations").where("participantUids", "array-contains", BOB_UID).get());
  await assertFails(charlieDb.collection("conversations").doc(dmId).get());

  // Spoofed lastSenderId on update -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).update({
      lastMessage: "Spoofed update",
      lastSenderId: BOB_UID,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Mutating participantUids on update -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).update({
      participantUids: [ALICE_UID, BOB_UID, CHARLIE_UID],
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Valid message send + preview update in atomic transaction -> allowed
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 1000);
      tx.set(aliceDb.collection("conversations").doc(dmId).collection("messages").doc("msg_1"), {
        conversationId: dmId,
        senderId: ALICE_UID,
        participantUids: pair,
        text: "Hey Bob! Ready for coffee?",
        createdAt: ts,
      });
      tx.update(aliceDb.collection("conversations").doc(dmId), {
        lastMessage: "Hey Bob! Ready for coffee?",
        lastSenderId: ALICE_UID,
        updatedAt: ts,
      });
    })
  );

  // Participants can read/list messages; outsider Charlie denied
  await assertSucceeds(bobDb.collection("conversations").doc(dmId).collection("messages").get());
  await assertFails(charlieDb.collection("conversations").doc(dmId).collection("messages").get());
  await assertFails(charlieDb.collection("conversations").doc(dmId).collection("messages").doc("msg_1").get());
});

test("Build 03F: messages validate sender, participant match, text bounds, and immutability", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const now = new Date(Date.now() - 3000);
  const pair = [ALICE_UID, BOB_UID].sort();
  const dmId = `dm_${pair[0]}_${pair[1]}`;

  await assertSucceeds(
    aliceDb.collection("conversations").doc(dmId).set({
      participantUids: pair,
      title: "Alice & Bob",
      lastMessage: "",
      lastSenderId: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Sender impersonation -> rejected
  await assertFails(
    bobDb.collection("conversations").doc(dmId).collection("messages").doc("msg_imp").set({
      conversationId: dmId,
      senderId: ALICE_UID,
      participantUids: pair,
      text: "Pretending to be Alice",
      createdAt: now,
    })
  );

  // Outsider sending -> rejected
  await assertFails(
    charlieDb.collection("conversations").doc(dmId).collection("messages").doc("msg_out").set({
      conversationId: dmId,
      senderId: CHARLIE_UID,
      participantUids: [ALICE_UID, BOB_UID, CHARLIE_UID],
      text: "Injecting myself",
      createdAt: now,
    })
  );

  // Mismatched participantUids (adding Charlie even as Alice) -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).collection("messages").doc("msg_bad_p").set({
      conversationId: dmId,
      senderId: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID, CHARLIE_UID],
      text: "Leaking chat to Charlie",
      createdAt: now,
    })
  );

  // Empty, whitespace-only, and oversized (> 1000 chars) messages -> rejected
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).collection("messages").doc("msg_empty").set({
      conversationId: dmId,
      senderId: ALICE_UID,
      participantUids: pair,
      text: "",
      createdAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).collection("messages").doc("msg_ws").set({
      conversationId: dmId,
      senderId: ALICE_UID,
      participantUids: pair,
      text: "   \n\t  ",
      createdAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("conversations").doc(dmId).collection("messages").doc("msg_big").set({
      conversationId: dmId,
      senderId: ALICE_UID,
      participantUids: pair,
      text: "a".repeat(1001),
      createdAt: now,
    })
  );

  // Exactly 1000 chars -> allowed
  await assertSucceeds(
    bobDb.collection("conversations").doc(dmId).collection("messages").doc("msg_ok").set({
      conversationId: dmId,
      senderId: BOB_UID,
      participantUids: pair,
      text: "b".repeat(1000),
      createdAt: now,
    })
  );

  // Messages are immutable (update & delete rejected)
  await assertFails(
    bobDb.collection("conversations").doc(dmId).collection("messages").doc("msg_ok").update({
      text: "Edited",
    })
  );
  await assertFails(
    bobDb.collection("conversations").doc(dmId).collection("messages").doc("msg_ok").delete()
  );
});

test("Build 03F: blocked users cannot create conversations, update previews, or send messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);
  const pair = [ALICE_UID, BOB_UID].sort();
  const dmId = `dm_${pair[0]}_${pair[1]}`;

  // Seed existing conversation before block
  await assertSucceeds(
    aliceDb.collection("conversations").doc(dmId).set({
      participantUids: pair,
      title: "Alice & Bob",
      lastMessage: "Initial",
      lastSenderId: ALICE_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Alice blocks Bob
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blockedUsers").doc(BOB_UID).set({
      blockerId: ALICE_UID,
      blockedUserId: BOB_UID,
      createdAt: now,
    })
  );

  // Blocked Bob cannot send message or update conversation
  await assertFails(
    bobDb.collection("conversations").doc(dmId).collection("messages").doc("msg_blocked").set({
      conversationId: dmId,
      senderId: BOB_UID,
      participantUids: pair,
      text: "Are you there?",
      createdAt: new Date(Date.now() - 500),
    })
  );
  await assertFails(
    bobDb.collection("conversations").doc(dmId).update({
      lastMessage: "Blocked update",
      lastSenderId: BOB_UID,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Creating a brand-new conversation between blocked pair -> rejected
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  await assertSucceeds(
    charlieDb.collection("users").doc(CHARLIE_UID).collection("blockedUsers").doc(BOB_UID).set({
      blockerId: CHARLIE_UID,
      blockedUserId: BOB_UID,
      createdAt: now,
    })
  );
  const pairBC = [BOB_UID, CHARLIE_UID].sort();
  await assertFails(
    bobDb.collection("conversations").doc(`dm_${pairBC[0]}_${pairBC[1]}`).set({
      participantUids: pairBC,
      title: "Blocked DM",
      lastMessage: "",
      lastSenderId: BOB_UID,
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Build 03F: persistent feed likes enforce atomic count updates, uniqueness, and post accessibility", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  // Public post & private post by Alice
  await assertSucceeds(
    aliceDb.collection("posts").doc("post_like_pub").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice",
      caption: "Public hangout note",
      mediaType: "TEXT",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("posts").doc("post_like_priv").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice",
      caption: "Private note",
      mediaType: "TEXT",
      visibility: "FRIENDS",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Forged likesCount bump without like doc -> rejected
  await assertFails(
    bobDb.collection("posts").doc("post_like_pub").update({
      likesCount: 1,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Standalone like doc without atomic likesCount +1 -> rejected
  await assertFails(
    bobDb.collection("posts").doc("post_like_pub").collection("likes").doc(BOB_UID).set({
      postId: "post_like_pub",
      userId: BOB_UID,
      createdAt: now,
    })
  );

  // Valid atomic like by Bob -> allowed
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 1000);
      const postRef = bobDb.collection("posts").doc("post_like_pub");
      const likeRef = postRef.collection("likes").doc(BOB_UID);
      tx.set(likeRef, { postId: "post_like_pub", userId: BOB_UID, createdAt: ts });
      tx.update(postRef, { likesCount: 1, updatedAt: ts });
    })
  );

  // Duplicate like by Bob -> rejected
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 800);
      const postRef = bobDb.collection("posts").doc("post_like_pub");
      const likeRef = postRef.collection("likes").doc(BOB_UID);
      tx.set(likeRef, { postId: "post_like_pub", userId: BOB_UID, createdAt: ts });
      tx.update(postRef, { likesCount: 2, updatedAt: ts });
    })
  );

  // Liking non-existent or non-public post -> rejected
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 800);
      const postRef = bobDb.collection("posts").doc("post_missing");
      tx.set(postRef.collection("likes").doc(BOB_UID), {
        postId: "post_missing",
        userId: BOB_UID,
        createdAt: ts,
      });
    })
  );
  await assertFails(
    bobDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 800);
      const postRef = bobDb.collection("posts").doc("post_like_priv");
      tx.set(postRef.collection("likes").doc(BOB_UID), {
        postId: "post_like_priv",
        userId: BOB_UID,
        createdAt: ts,
      });
      tx.update(postRef, { likesCount: 1, updatedAt: ts });
    })
  );

  // Valid atomic unlike by Bob -> allowed
  await assertSucceeds(
    bobDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 500);
      const postRef = bobDb.collection("posts").doc("post_like_pub");
      const likeRef = postRef.collection("likes").doc(BOB_UID);
      tx.delete(likeRef);
      tx.update(postRef, { likesCount: 0, updatedAt: ts });
    })
  );

  // Orphan like cleanup after author deletes post -> allowed
  await assertSucceeds(
    aliceDb.runTransaction(async (tx) => {
      const ts = new Date(Date.now() - 400);
      const postRef = aliceDb.collection("posts").doc("post_like_pub");
      tx.set(postRef.collection("likes").doc(ALICE_UID), {
        postId: "post_like_pub",
        userId: ALICE_UID,
        createdAt: ts,
      });
      tx.update(postRef, { likesCount: 1, updatedAt: ts });
    })
  );
  await assertSucceeds(aliceDb.collection("posts").doc("post_like_pub").delete());
  await assertSucceeds(
    aliceDb.collection("posts").doc("post_like_pub").collection("likes").doc(ALICE_UID).delete()
  );
});

test("Build 03F: private feed bookmarks are strictly owner-only and reject missing/private posts", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 3000);

  await assertSucceeds(
    aliceDb.collection("posts").doc("post_bm_pub").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice",
      caption: "Great brunch spot",
      mediaType: "TEXT",
      visibility: "PUBLIC",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    aliceDb.collection("posts").doc("post_bm_priv").set({
      authorId: ALICE_UID,
      authorName: "Alice",
      authorUsername: "alice",
      caption: "Draft note",
      mediaType: "TEXT",
      visibility: "FRIENDS",
      likesCount: 0,
      commentsCount: 0,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Bob bookmarks Alice's public post -> allowed
  const bobBmRef = bobDb.collection("users").doc(BOB_UID).collection("bookmarks").doc("post_bm_pub");
  await assertSucceeds(
    bobBmRef.set({
      userId: BOB_UID,
      postId: "post_bm_pub",
      createdAt: now,
    })
  );

  // Owner read & list -> allowed; update -> denied
  await assertSucceeds(bobBmRef.get());
  await assertSucceeds(bobDb.collection("users").doc(BOB_UID).collection("bookmarks").get());
  await assertFails(bobBmRef.update({ createdAt: new Date(Date.now() - 1000) }));

  // Other user (Alice) cannot read, list, create, or delete Bob's bookmarks
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("bookmarks").doc("post_bm_pub").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("bookmarks").get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("bookmarks").doc("post_bm_pub").delete());

  // Bookmarking missing or non-public post -> rejected
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("bookmarks").doc("post_missing").set({
      userId: BOB_UID,
      postId: "post_missing",
      createdAt: now,
    })
  );
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("bookmarks").doc("post_bm_priv").set({
      userId: BOB_UID,
      postId: "post_bm_priv",
      createdAt: now,
    })
  );

  // Owner can remove bookmark even after post is deleted
  await assertSucceeds(aliceDb.collection("posts").doc("post_bm_pub").delete());
  await assertSucceeds(bobBmRef.delete());
});

test("Build 03G: fcmTokens support owner-only multi-device CRUD and block outsiders/invalid payloads", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  const tok1Ref = aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_device_one");
  const tok2Ref = aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_device_two");

  // Multi-device registration -> allowed
  await assertSucceeds(
    tok1Ref.set({
      userId: ALICE_UID,
      token: "fcm_token_device_one_valid_123456",
      platform: "ANDROID",
      appVersion: "1.0.0",
      deviceLabel: "Pixel 8",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertSucceeds(
    tok2Ref.set({
      userId: ALICE_UID,
      token: "fcm_token_device_two_valid_789012",
      platform: "ANDROID",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Owner read, list, update (rotation), delete -> allowed
  await assertSucceeds(tok1Ref.get());
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").get());
  await assertSucceeds(
    tok1Ref.update({
      token: "fcm_token_device_one_rotated_99999",
      updatedAt: new Date(Date.now() - 500),
    })
  );
  await assertSucceeds(tok2Ref.delete());

  // Outsider (Bob) cannot read, list, create, update, or delete Alice's tokens
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_device_one").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_bob_inject").set({
      userId: ALICE_UID,
      token: "fcm_token_injected_by_bob_123456",
      platform: "ANDROID",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_device_one").delete());

  // Invalid platform or short token -> rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_bad_platform").set({
      userId: ALICE_UID,
      token: "fcm_token_valid_length_123456789",
      platform: "WEB",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc("tok_short").set({
      userId: ALICE_UID,
      token: "short",
      platform: "ANDROID",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Build 03G: notificationPreferences are strictly owner-only default doc and owner-deletable for account deletion", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  const prefRef = aliceDb.collection("users").doc(ALICE_UID).collection("notificationPreferences").doc("default");

  await assertSucceeds(
    prefRef.set({
      userId: ALICE_UID,
      enabled: true,
      messages: true,
      events: true,
      meetups: false,
      friendships: true,
      feedActivity: true,
      accountAndSafety: true,
      updatedAt: now,
    })
  );

  // Owner read & update -> allowed
  await assertSucceeds(prefRef.get());
  await assertSucceeds(prefRef.update({ messages: false, updatedAt: new Date(Date.now() - 500) }));

  // Non-default doc ID -> rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("notificationPreferences").doc("other").set({
      userId: ALICE_UID,
      enabled: true,
      messages: true,
      events: true,
      meetups: true,
      friendships: true,
      feedActivity: true,
      accountAndSafety: true,
      updatedAt: now,
    })
  );

  // Outsider read, update, and delete -> denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("notificationPreferences").doc("default").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("notificationPreferences").doc("default").update({ enabled: false, updatedAt: now })
  );
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("notificationPreferences").doc("default").delete());

  // Owner delete of default doc (account deletion cleanup) -> allowed
  await assertSucceeds(prefRef.delete());
});

test("Build 03G: notifications enforce extended schema, owner-only access, and block cross-user spoofing", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const now = new Date(Date.now() - 2000);

  // Extended routing fields & new types (MESSAGE, FEED, SAFETY) for self -> allowed
  await assertSucceeds(
    aliceDb.collection("notifications").doc("notif_self_msg").set({
      userId: ALICE_UID,
      type: "MESSAGE",
      category: "CHAT_MESSAGE",
      title: "Reminder",
      body: "Sent you a message",
      read: false,
      actorId: BOB_UID,
      actorName: "Bob",
      targetType: "CONVERSATION",
      targetId: `dm_${[ALICE_UID, BOB_UID].sort().join("_")}`,
      secondaryId: "msg_1",
      dedupeKey: "notif_self_msg",
      createdAt: now,
    })
  );

  // Client cannot forge a notification addressed to another user
  await assertFails(
    aliceDb.collection("notifications").doc("notif_spoof_bob").set({
      userId: BOB_UID,
      type: "SAFETY",
      title: "Fake Alert",
      body: "Spoofed notification",
      read: false,
      createdAt: now,
    })
  );

  // Owner can mark read only; mutating body/title/type -> rejected
  await assertSucceeds(aliceDb.collection("notifications").doc("notif_self_msg").update({ read: true }));
  await assertFails(
    aliceDb.collection("notifications").doc("notif_self_msg").update({ body: "Tampered", read: true })
  );

  // Outsider cannot read, list, update, or delete Alice's notification
  await assertFails(bobDb.collection("notifications").doc("notif_self_msg").get());
  await assertFails(bobDb.collection("notifications").where("userId", "==", ALICE_UID).get());
  await assertFails(bobDb.collection("notifications").doc("notif_self_msg").update({ read: true }));
  await assertFails(bobDb.collection("notifications").doc("notif_self_msg").delete());
});

test("Build 03G: notificationDeliveryLogs are strictly server-only (no client read/write)", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("notificationDeliveryLogs").doc("log_1").get());
  await assertFails(aliceDb.collection("notificationDeliveryLogs").get());
  await assertFails(
    aliceDb.collection("notificationDeliveryLogs").doc("log_1").set({
      status: "SENT",
      dedupeKey: "log_1",
    })
  );
});

test("Build 03K: cross-account public event discovery works with exact Kotlin payload while keeping privacy, host-only edits, and blocks enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const nowMs = Date.now();
  const now = new Date(nowMs - 2000);
  const startMs = nowMs + 3600 * 1000;
  const endMs = nowMs + 7200 * 1000;

  // Exact field set written by DiscoveryRepository.createEvent(...)
  const publicEventPayload = {
    hostId: ALICE_UID,
    hostName: "Alice Host",
    title: "Cross-Account Coffee Hangout",
    description: "Testing live discovery from another Google account.",
    category: "COFFEE",
    areaLabel: "Downtown Area",
    coarseLat: 28.61,
    coarseLng: 77.21,
    visibility: "PUBLIC",
    attendeeCount: 1,
    maxAttendees: 12,
    scheduledLabel: "Today, 6:00 PM",
    startTimeMillis: startMs,
    endTimeMillis: endMs,
    startTimestamp: new Date(startMs),
    endTimestamp: new Date(endMs),
    hasBanner: false,
    requiresApproval: false,
    status: "ACTIVE",
    createdAt: now,
    updatedAt: now,
  };

  await assertSucceeds(
    aliceDb.collection("events").doc("ev_b03k_public").set(publicEventPayload)
  );

  // Private event created by Alice with the same Kotlin schema
  await assertSucceeds(
    aliceDb.collection("events").doc("ev_b03k_private").set({
      ...publicEventPayload,
      title: "Private Study Session",
      visibility: "PRIVATE",
    })
  );

  // Account B can get AND list Account A's PUBLIC event using the exact single-field app query
  const bobGet = await assertSucceeds(bobDb.collection("events").doc("ev_b03k_public").get());
  if (!bobGet.exists || bobGet.data().hostId !== ALICE_UID) {
    throw new Error("Expected Account B get() to return Account A's public event.");
  }
  const bobList = await assertSucceeds(
    bobDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get()
  );
  const foundIds = bobList.docs.map((d) => d.id);
  if (!foundIds.includes("ev_b03k_public")) {
    throw new Error(`Expected Account B PUBLIC query to contain ev_b03k_public, got: ${foundIds}`);
  }
  if (foundIds.includes("ev_b03k_private")) {
    throw new Error("Private event leaked into Account B PUBLIC query.");
  }

  // Account B cannot read or query Alice's PRIVATE event
  await assertFails(bobDb.collection("events").doc("ev_b03k_private").get());
  await assertFails(bobDb.collection("events").where("visibility", "==", "PRIVATE").get());

  // Host-only edit & delete protections remain enforced
  await assertFails(
    bobDb.collection("events").doc("ev_b03k_public").update({
      title: "Tampered Title",
      updatedAt: new Date(nowMs - 500),
    })
  );
  await assertFails(
    bobDb.collection("events").doc("ev_b03k_public").update({
      visibility: "PRIVATE",
      updatedAt: new Date(nowMs - 500),
    })
  );
  await assertFails(
    bobDb.collection("events").doc("ev_b03k_public").update({
      status: "CANCELLED",
      updatedAt: new Date(nowMs - 500),
    })
  );
  await assertFails(bobDb.collection("events").doc("ev_b03k_public").delete());

  // Block protection: once Alice blocks Bob, Bob cannot join or be invited to Alice's public event
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("blockedUsers").doc(BOB_UID).set({
      blockerId: ALICE_UID,
      blockedUserId: BOB_UID,
      blockedDisplayName: "Bob",
      reason: "Test block",
      createdAt: now,
    })
  );
  await assertFails(
    bobDb.collection("events").doc("ev_b03k_public").collection("attendees").doc(BOB_UID).set({
      eventId: "ev_b03k_public",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: now,
      updatedAt: now,
    })
  );
  await assertFails(
    aliceDb.collection("events").doc("ev_b03k_public").collection("invitations").doc(BOB_UID).set({
      eventId: "ev_b03k_public",
      hostId: ALICE_UID,
      hostName: "Alice Host",
      eventTitle: "Cross-Account Coffee Hangout",
      inviteeId: BOB_UID,
      inviteeName: "Bob",
      status: "PENDING",
      createdAt: now,
      updatedAt: now,
    })
  );
});

test("Build 03K: bidirectional cross-account event discovery (A -> B and B -> A) matches app queries and keeps rules-as-constraints enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const nowMs = Date.now();
  const now = new Date(nowMs - 2000);
  const startMs = nowMs + 3600 * 1000;
  const endMs = nowMs + 7200 * 1000;

  const makePayload = (hostId, hostName, title, visibility) => ({
    hostId,
    hostName,
    hostPhotoUrl: "https://example.com/avatar.jpg",
    title,
    description: "Bidirectional discovery verification.",
    category: "COFFEE",
    areaLabel: "Central Area",
    coarseLat: 28.61,
    coarseLng: 77.21,
    visibility,
    attendeeCount: 1,
    maxAttendees: 15,
    scheduledLabel: "Today, 6:00 PM",
    startTimeMillis: startMs,
    endTimeMillis: endMs,
    startTimestamp: new Date(startMs),
    endTimestamp: new Date(endMs),
    venueLabel: "Corner Cafe",
    contributionDetails: "Pay your own",
    rules: "Be kind",
    hasBanner: false,
    requiresApproval: false,
    status: "ACTIVE",
    createdAt: now,
    updatedAt: now,
  });

  // Both Account A and Account B create PUBLIC and PRIVATE events using the full Kotlin field set
  await assertSucceeds(
    aliceDb.collection("events").doc("ev_a_pub").set(makePayload(ALICE_UID, "Alice", "Alice Public Coffee", "PUBLIC"))
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("ev_a_priv").set(makePayload(ALICE_UID, "Alice", "Alice Private Hangout", "PRIVATE"))
  );
  await assertSucceeds(
    bobDb.collection("events").doc("ev_b_pub").set(makePayload(BOB_UID, "Bob", "Bob Public Coffee", "PUBLIC"))
  );
  await assertSucceeds(
    bobDb.collection("events").doc("ev_b_priv").set(makePayload(BOB_UID, "Bob", "Bob Private Hangout", "PRIVATE"))
  );

  // Direction 1: Account A -> Account B (exact app discovery query)
  const bobPublicSnap = await assertSucceeds(
    bobDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get()
  );
  const bobPublicIds = bobPublicSnap.docs.map((d) => d.id);
  if (!bobPublicIds.includes("ev_a_pub") || !bobPublicIds.includes("ev_b_pub")) {
    throw new Error(`Account B PUBLIC query missing expected public events: ${bobPublicIds}`);
  }
  if (bobPublicIds.includes("ev_a_priv") || bobPublicIds.includes("ev_b_priv")) {
    throw new Error(`Account B PUBLIC query leaked private events: ${bobPublicIds}`);
  }
  const bobGetsAlicePub = await assertSucceeds(bobDb.collection("events").doc("ev_a_pub").get());
  if (!bobGetsAlicePub.exists || bobGetsAlicePub.data().hostId !== ALICE_UID) {
    throw new Error("Account B could not get() Account A public event.");
  }

  // Direction 2: Account B -> Account A (exact app discovery query)
  const alicePublicSnap = await assertSucceeds(
    aliceDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get()
  );
  const alicePublicIds = alicePublicSnap.docs.map((d) => d.id);
  if (!alicePublicIds.includes("ev_b_pub") || !alicePublicIds.includes("ev_a_pub")) {
    throw new Error(`Account A PUBLIC query missing expected public events: ${alicePublicIds}`);
  }
  if (alicePublicIds.includes("ev_a_priv") || alicePublicIds.includes("ev_b_priv")) {
    throw new Error(`Account A PUBLIC query leaked private events: ${alicePublicIds}`);
  }
  const aliceGetsBobPub = await assertSucceeds(aliceDb.collection("events").doc("ev_b_pub").get());
  if (!aliceGetsBobPub.exists || aliceGetsBobPub.data().hostId !== BOB_UID) {
    throw new Error("Account A could not get() Account B public event.");
  }

  // Creator self-hosted queries (Profile -> Events) work for own UID only (includes PRIVATE)
  const aliceHosted = await assertSucceeds(
    aliceDb.collection("events").where("hostId", "==", ALICE_UID).limit(100).get()
  );
  const aliceHostedIds = aliceHosted.docs.map((d) => d.id);
  if (!aliceHostedIds.includes("ev_a_pub") || !aliceHostedIds.includes("ev_a_priv")) {
    throw new Error(`Alice self-hosted query missing own events: ${aliceHostedIds}`);
  }
  const bobHosted = await assertSucceeds(
    bobDb.collection("events").where("hostId", "==", BOB_UID).limit(100).get()
  );
  const bobHostedIds = bobHosted.docs.map((d) => d.id);
  if (!bobHostedIds.includes("ev_b_pub") || !bobHostedIds.includes("ev_b_priv")) {
    throw new Error(`Bob self-hosted query missing own events: ${bobHostedIds}`);
  }

  // Rules are not filters: cross-account hostId queries & unfiltered list queries are denied
  await assertFails(aliceDb.collection("events").where("hostId", "==", BOB_UID).limit(100).get());
  await assertFails(bobDb.collection("events").where("hostId", "==", ALICE_UID).limit(100).get());
  await assertFails(aliceDb.collection("events").get());
  await assertFails(bobDb.collection("events").get());

  // Cross-account private event get/list denied in both directions
  await assertFails(bobDb.collection("events").doc("ev_a_priv").get());
  await assertFails(aliceDb.collection("events").doc("ev_b_priv").get());
  await assertFails(bobDb.collection("events").where("visibility", "==", "PRIVATE").get());
  await assertFails(aliceDb.collection("events").where("visibility", "==", "PRIVATE").get());

  // Unauthenticated access denied
  await assertFails(unauthDb.collection("events").doc("ev_a_pub").get());
  await assertFails(unauthDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get());
});


test("Build 03K: bidirectional cross-account event discovery (A -> B and B -> A) matches app queries and keeps rules-as-constraints enforced", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const nowMs = Date.now();
  const now = new Date(nowMs - 2000);
  const startMs = nowMs + 3600 * 1000;
  const endMs = nowMs + 7200 * 1000;

  const makePayload = (hostId, hostName, title, visibility) => ({
    hostId,
    hostName,
    hostPhotoUrl: "https://example.com/avatar.jpg",
    title,
    description: "Bidirectional discovery verification.",
    category: "COFFEE",
    areaLabel: "Central Area",
    coarseLat: 28.61,
    coarseLng: 77.21,
    visibility,
    attendeeCount: 1,
    maxAttendees: 15,
    scheduledLabel: "Today, 6:00 PM",
    startTimeMillis: startMs,
    endTimeMillis: endMs,
    startTimestamp: new Date(startMs),
    endTimestamp: new Date(endMs),
    venueLabel: "Corner Cafe",
    contributionDetails: "Pay your own",
    rules: "Be kind",
    hasBanner: false,
    requiresApproval: false,
    status: "ACTIVE",
    createdAt: now,
    updatedAt: now,
  });

  // Both Account A and Account B create PUBLIC and PRIVATE events using the full Kotlin field set
  await assertSucceeds(
    aliceDb.collection("events").doc("ev_a_pub").set(makePayload(ALICE_UID, "Alice", "Alice Public Coffee", "PUBLIC"))
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("ev_a_priv").set(makePayload(ALICE_UID, "Alice", "Alice Private Hangout", "PRIVATE"))
  );
  await assertSucceeds(
    bobDb.collection("events").doc("ev_b_pub").set(makePayload(BOB_UID, "Bob", "Bob Public Coffee", "PUBLIC"))
  );
  await assertSucceeds(
    bobDb.collection("events").doc("ev_b_priv").set(makePayload(BOB_UID, "Bob", "Bob Private Hangout", "PRIVATE"))
  );

  // Direction 1: Account A -> Account B (exact app discovery query)
  const bobPublicSnap = await assertSucceeds(
    bobDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get()
  );
  const bobPublicIds = bobPublicSnap.docs.map((d) => d.id);
  if (!bobPublicIds.includes("ev_a_pub") || !bobPublicIds.includes("ev_b_pub")) {
    throw new Error(`Account B PUBLIC query missing expected public events: ${bobPublicIds}`);
  }
  if (bobPublicIds.includes("ev_a_priv") || bobPublicIds.includes("ev_b_priv")) {
    throw new Error(`Account B PUBLIC query leaked private events: ${bobPublicIds}`);
  }
  const bobGetsAlicePub = await assertSucceeds(bobDb.collection("events").doc("ev_a_pub").get());
  if (!bobGetsAlicePub.exists || bobGetsAlicePub.data().hostId !== ALICE_UID) {
    throw new Error("Account B could not get() Account A public event.");
  }

  // Direction 2: Account B -> Account A (exact app discovery query)
  const alicePublicSnap = await assertSucceeds(
    aliceDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get()
  );
  const alicePublicIds = alicePublicSnap.docs.map((d) => d.id);
  if (!alicePublicIds.includes("ev_b_pub") || !alicePublicIds.includes("ev_a_pub")) {
    throw new Error(`Account A PUBLIC query missing expected public events: ${alicePublicIds}`);
  }
  if (alicePublicIds.includes("ev_a_priv") || alicePublicIds.includes("ev_b_priv")) {
    throw new Error(`Account A PUBLIC query leaked private events: ${alicePublicIds}`);
  }
  const aliceGetsBobPub = await assertSucceeds(aliceDb.collection("events").doc("ev_b_pub").get());
  if (!aliceGetsBobPub.exists || aliceGetsBobPub.data().hostId !== BOB_UID) {
    throw new Error("Account A could not get() Account B public event.");
  }

  // Creator self-hosted queries (Profile -> Events) work for own UID only (includes PRIVATE)
  const aliceHosted = await assertSucceeds(
    aliceDb.collection("events").where("hostId", "==", ALICE_UID).limit(100).get()
  );
  const aliceHostedIds = aliceHosted.docs.map((d) => d.id);
  if (!aliceHostedIds.includes("ev_a_pub") || !aliceHostedIds.includes("ev_a_priv")) {
    throw new Error(`Alice self-hosted query missing own events: ${aliceHostedIds}`);
  }
  const bobHosted = await assertSucceeds(
    bobDb.collection("events").where("hostId", "==", BOB_UID).limit(100).get()
  );
  const bobHostedIds = bobHosted.docs.map((d) => d.id);
  if (!bobHostedIds.includes("ev_b_pub") || !bobHostedIds.includes("ev_b_priv")) {
    throw new Error(`Bob self-hosted query missing own events: ${bobHostedIds}`);
  }

  // Rules are not filters: cross-account hostId queries & unfiltered list queries are denied
  await assertFails(aliceDb.collection("events").where("hostId", "==", BOB_UID).limit(100).get());
  await assertFails(bobDb.collection("events").where("hostId", "==", ALICE_UID).limit(100).get());
  await assertFails(aliceDb.collection("events").get());
  await assertFails(bobDb.collection("events").get());

  // Cross-account private event get/list denied in both directions
  await assertFails(bobDb.collection("events").doc("ev_a_priv").get());
  await assertFails(aliceDb.collection("events").doc("ev_b_priv").get());
  await assertFails(bobDb.collection("events").where("visibility", "==", "PRIVATE").get());
  await assertFails(aliceDb.collection("events").where("visibility", "==", "PRIVATE").get());

  // Unauthenticated access denied
  await assertFails(unauthDb.collection("events").doc("ev_a_pub").get());
  await assertFails(unauthDb.collection("events").where("visibility", "==", "PUBLIC").limit(250).get());
});

test("Task 4: Pre-Start Conversation and Event Memories enforce server-time lifecycle and timestamp integrity", async () => {
  const firebaseCompat = require("firebase/compat/app");
  require("firebase/compat/firestore");
  const serverNow = () => firebaseCompat.firestore.FieldValue.serverTimestamp();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const nowMs = Date.now();
  const pastCreated = new Date(nowMs - 5000);
  const futureStartMs = nowMs + 2 * 60 * 60 * 1000;
  const futureEndMs = nowMs + 5 * 60 * 60 * 1000;

  const baseEvent = (overrides = {}) => ({
    hostId: ALICE_UID,
    hostName: "Alice",
    title: "Evening Walk & Coffee",
    description: "Meet at the main gate.",
    category: "COFFEE",
    areaLabel: "Central Park",
    coarseLat: 37.77,
    coarseLng: -122.43,
    visibility: "PUBLIC",
    attendeeCount: 1,
    maxAttendees: 10,
    scheduledLabel: "Today, later",
    startTimeMillis: futureStartMs,
    endTimeMillis: futureEndMs,
    startTimestamp: new Date(futureStartMs),
    endTimestamp: new Date(futureEndMs),
    requiresApproval: false,
    status: "ACTIVE",
    createdAt: pastCreated,
    updatedAt: pastCreated,
    ...overrides,
  });

  // 1. Fabricated past startedAt on create is rejected
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_forged").set(
      baseEvent({ startedAt: new Date(nowMs - 60000) })
    )
  );

  // 2. Inconsistent startTimestamp vs startTimeMillis is rejected
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_mismatch").set(
      baseEvent({
        startTimeMillis: futureStartMs,
        startTimestamp: new Date(nowMs - 60000),
      })
    )
  );

  // 3. Valid upcoming event created + Bob joins as APPROVED attendee
  await assertSucceeds(aliceDb.collection("events").doc("evt_t4_main").set(baseEvent()));
  await assertSucceeds(
    bobDb.collection("events").doc("evt_t4_main").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_t4_main",
      userId: BOB_UID,
      displayName: "Bob",
      status: "APPROVED",
      createdAt: pastCreated,
      updatedAt: pastCreated,
    })
  );

  // 4. Pre-Start Conversation comment succeeds before event start
  await assertSucceeds(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("c_pre_1").set({
      eventId: "evt_t4_main",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "What gate are we meeting at?",
      kind: "CONVERSATION",
      createdAt: pastCreated,
      updatedAt: pastCreated,
    })
  );

  // 5. Event Memory (both comments kind=MEMORY and eventMemories) REJECTED before event starts
  await assertFails(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("m_early_cmt").set({
      eventId: "evt_t4_main",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Trying to post early memory",
      kind: "MEMORY",
      createdAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    bobDb.collection("eventMemories").doc("m_early_mem").set({
      eventId: "evt_t4_main",
      authorId: BOB_UID,
      authorName: "Bob",
      caption: "Trying to bypass UI via eventMemories",
      visibility: "PUBLIC",
      createdAt: serverNow(),
    })
  );

  // 6. Host cannot backdate startTimestamp or forge startedAt in the past to unlock memories early
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_main").update({
      startTimeMillis: nowMs - 60000,
      startTimestamp: new Date(nowMs - 60000),
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_main").update({
      startedAt: new Date(nowMs - 60000),
      updatedAt: serverNow(),
    })
  );

  // 7. Missing startTimestamp / startedAt event rejects memory publication
  const noStartEvent = baseEvent();
  delete noStartEvent.startTimeMillis;
  delete noStartEvent.endTimeMillis;
  delete noStartEvent.startTimestamp;
  delete noStartEvent.endTimestamp;
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_t4_nostart").set(noStartEvent)
  );
  await assertFails(
    aliceDb.collection("eventMemories").doc("m_nostart").set({
      eventId: "evt_t4_nostart",
      authorId: ALICE_UID,
      authorName: "Alice",
      caption: "No start time set yet",
      visibility: "PUBLIC",
      createdAt: serverNow(),
    })
  );

  // 8. Host explicitly starts event with serverTimestamp(); startedAt is then immutable
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_t4_main").update({
      startedAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_main").update({
      startedAt: serverNow(),
      updatedAt: serverNow(),
    })
  );

  // 9. Post-start Memory accepted with server timestamp for host & approved attendee
  await assertSucceeds(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("m_ok_1").set({
      eventId: "evt_t4_main",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "Awesome walk!",
      kind: "MEMORY",
      createdAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  await assertSucceeds(
    bobDb.collection("eventMemories").doc("m_ok_1").set({
      eventId: "evt_t4_main",
      eventTitle: "Evening Walk & Coffee",
      authorId: BOB_UID,
      authorName: "Bob",
      caption: "Awesome walk!",
      visibility: "PUBLIC",
      createdAt: serverNow(),
      updatedAt: serverNow(),
    })
  );

  // 10. Manipulated client createdAt on post-start memory is rejected
  await assertFails(
    bobDb.collection("eventMemories").doc("m_bad_ts").set({
      eventId: "evt_t4_main",
      authorId: BOB_UID,
      authorName: "Bob",
      caption: "Backdated memory",
      visibility: "PUBLIC",
      createdAt: new Date(nowMs - 3600000),
    })
  );

  // 11. Unauthorized non-participant (Charlie) cannot publish memory
  await assertFails(
    charlieDb.collection("eventMemories").doc("m_charlie").set({
      eventId: "evt_t4_main",
      authorId: CHARLIE_UID,
      authorName: "Charlie",
      caption: "Wasn't invited",
      visibility: "PUBLIC",
      createdAt: serverNow(),
    })
  );

  // 12. Comment kind cannot be mutated on edit; ownership & host moderation stay intact
  await assertFails(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("c_pre_1").update({
      text: "Trying to promote comment to memory",
      kind: "MEMORY",
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("m_ok_1").update({
      text: "Changed mind",
      kind: "CONVERSATION",
      updatedAt: serverNow(),
    })
  );
  await assertSucceeds(
    bobDb.collection("events").doc("evt_t4_main").collection("comments").doc("c_pre_1").update({
      text: "Updated question: main or east gate?",
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    charlieDb.collection("events").doc("evt_t4_main").collection("comments").doc("c_pre_1").delete()
  );
  await assertSucceeds(
    aliceDb.collection("eventMemories").doc("m_ok_1").delete()
  );

  // 13. Cancelled event requires server-controlled cancelledAt and rejects new memories even if startedAt was previously set
  await assertFails(
    aliceDb.collection("events").doc("evt_t4_main").update({
      status: "CANCELLED",
      updatedAt: serverNow(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_t4_main").update({
      status: "CANCELLED",
      cancelledAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  await assertFails(
    aliceDb.collection("eventMemories").doc("m_after_cancel").set({
      eventId: "evt_t4_main",
      authorId: ALICE_UID,
      authorName: "Alice",
      caption: "Should be blocked on cancelled event",
      visibility: "PUBLIC",
      createdAt: serverNow(),
    })
  );
});

test("Task 6: cancelledAt enforces server-controlled timestamps, immutability, and server-only maintenanceState", async () => {
  const firebaseCompat = require("firebase/compat/app");
  require("firebase/compat/firestore");
  const serverNow = () => firebaseCompat.firestore.FieldValue.serverTimestamp();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 60_000);

  const validEvent = (overrides = {}) => ({
    hostId: ALICE_UID,
    hostName: "Alice",
    title: "Evening Coffee Meetup",
    description: "Casual hangout.",
    category: "COFFEE",
    areaLabel: "SoMa",
    coarseLat: 37.78,
    coarseLng: -122.4,
    visibility: "PUBLIC",
    attendeeCount: 1,
    maxAttendees: 10,
    scheduledLabel: "Tomorrow 6 PM",
    status: "ACTIVE",
    createdAt: past,
    updatedAt: past,
    ...overrides,
  });

  // Cannot create CANCELLED event without cancelledAt or with backdated cancelledAt
  await assertFails(aliceDb.collection("events").doc("evt_t6_no_ts").set(validEvent({ status: "CANCELLED" })));
  await assertFails(
    aliceDb.collection("events").doc("evt_t6_past_ts").set(validEvent({ status: "CANCELLED", cancelledAt: past }))
  );
  // Cannot attach cancelledAt to ACTIVE event
  await assertFails(
    aliceDb.collection("events").doc("evt_t6_active_ts").set(validEvent({ status: "ACTIVE", cancelledAt: serverNow() }))
  );

  // Create ACTIVE event, reject forged cancelledAt or missing cancelledAt on cancel
  await assertSucceeds(aliceDb.collection("events").doc("evt_t6_main").set(validEvent()));
  await assertFails(
    aliceDb.collection("events").doc("evt_t6_main").update({ status: "CANCELLED", updatedAt: serverNow() })
  );
  await assertFails(
    aliceDb.collection("events").doc("evt_t6_main").update({
      status: "CANCELLED",
      cancelledAt: past,
      updatedAt: serverNow(),
    })
  );
  // Non-host cannot cancel
  await assertFails(
    bobDb.collection("events").doc("evt_t6_main").update({
      status: "CANCELLED",
      cancelledAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  // Valid host cancellation with serverTimestamp()
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_t6_main").update({
      status: "CANCELLED",
      cancelledAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  // Existing cancelledAt cannot be overwritten or removed while CANCELLED
  await assertFails(
    aliceDb.collection("events").doc("evt_t6_main").update({
      status: "CANCELLED",
      cancelledAt: serverNow(),
      updatedAt: serverNow(),
    })
  );
  // maintenanceState is strictly server-only (denied to clients)
  await assertFails(aliceDb.collection("maintenanceState").doc("cancelledEventCleanup").get());
  await assertFails(
    aliceDb.collection("maintenanceState").doc("cancelledEventCleanup").set({ lockedUntil: null })
  );
});

test("Account deletion step 5: legacy CANCELLED anonymize backfill, stray cancelledAt cleanup, and solo event deletion", async () => {
  const firebaseCompat = require("firebase/compat/app");
  require("firebase/compat/firestore");
  const { FieldValue } = firebaseCompat.firestore;
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const past = new Date(Date.now() - 60_000);

  const baseEvt = {
    hostId: ALICE_UID,
    hostName: "Alice",
    title: "Evening Coffee Meetup",
    description: "Casual hangout.",
    category: "COFFEE",
    areaLabel: "SoMa",
    coarseLat: 37.78,
    coarseLng: -122.4,
    visibility: "PUBLIC",
    attendeeCount: 2,
    maxAttendees: 10,
    scheduledLabel: "Tomorrow 6 PM",
    hasBanner: false,
    requiresApproval: true,
    createdAt: past,
    updatedAt: past,
  };

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("events").doc("evt_del_legacy_cancelled").set({ ...baseEvt, status: "CANCELLED" });
    await db.collection("events").doc("evt_del_cancelled_with_ts").set({ ...baseEvt, status: "CANCELLED", cancelledAt: past });
    await db.collection("events").doc("evt_del_completed_stray_ts").set({ ...baseEvt, status: "COMPLETED", cancelledAt: past });
    await db.collection("events").doc("evt_del_solo").set({
      ...baseEvt,
      visibility: "PRIVATE",
      attendeeCount: 1,
      hasBanner: true,
      status: "ACTIVE",
    });
    await db.collection("eventBanners").doc("evt_del_solo").set({
      eventId: "evt_del_solo",
      hostId: ALICE_UID,
      imageBase64: makeValidBase64(120),
      mimeType: "image/jpeg",
      byteSize: 120,
      width: 800,
      height: 400,
      updatedAt: past,
    });
    await db.collection("eventInvitations").doc(`evt_del_solo_${BOB_UID}`).set({
      eventId: "evt_del_solo",
      eventTitle: "Evening Coffee Meetup",
      hostId: ALICE_UID,
      hostName: "Alice",
      inviteeId: BOB_UID,
      status: "PENDING",
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("events").doc("evt_del_solo").collection("attendees").doc(BOB_UID).set({
      eventId: "evt_del_solo",
      userId: BOB_UID,
      displayName: "Bob",
      status: "REQUESTED",
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("events").doc("evt_del_solo").collection("comments").doc("c_solo_1").set({
      eventId: "evt_del_solo",
      authorId: BOB_UID,
      authorName: "Bob",
      text: "See you soon!",
      createdAt: past,
      updatedAt: past,
    });
  });

  // Legacy CANCELLED without cancelledAt denies anonymize update omitting cancelledAt, succeeds with serverTimestamp()
  await assertFails(
    aliceDb.collection("events").doc("evt_del_legacy_cancelled").update({
      hostName: "Deleted member",
      hostPhotoUrl: FieldValue.delete(),
      hasBanner: false,
      bannerUrl: FieldValue.delete(),
      updatedAt: FieldValue.serverTimestamp(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_del_legacy_cancelled").update({
      hostName: "Deleted member",
      hostPhotoUrl: FieldValue.delete(),
      hasBanner: false,
      bannerUrl: FieldValue.delete(),
      cancelledAt: FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    })
  );

  // Already-CANCELLED with cancelledAt succeeds when keeping cancelledAt untouched
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_del_cancelled_with_ts").update({
      hostName: "Deleted member",
      hostPhotoUrl: FieldValue.delete(),
      hasBanner: false,
      bannerUrl: FieldValue.delete(),
      updatedAt: FieldValue.serverTimestamp(),
    })
  );

  // COMPLETED with stray cancelledAt denies update retaining it, succeeds when deleting it
  await assertFails(
    aliceDb.collection("events").doc("evt_del_completed_stray_ts").update({
      hostName: "Deleted member",
      hostPhotoUrl: FieldValue.delete(),
      hasBanner: false,
      bannerUrl: FieldValue.delete(),
      updatedAt: FieldValue.serverTimestamp(),
    })
  );
  await assertSucceeds(
    aliceDb.collection("events").doc("evt_del_completed_stray_ts").update({
      hostName: "Deleted member",
      hostPhotoUrl: FieldValue.delete(),
      hasBanner: false,
      bannerUrl: FieldValue.delete(),
      cancelledAt: FieldValue.delete(),
      updatedAt: FieldValue.serverTimestamp(),
    })
  );

  // Solo hosted event cleanly deletes banner, invitations, non-approved attendees, comments, and event doc
  await assertSucceeds(aliceDb.collection("eventBanners").doc("evt_del_solo").delete());
  const invSnap = await assertSucceeds(
    aliceDb.collection("eventInvitations").where("eventId", "==", "evt_del_solo").where("hostId", "==", ALICE_UID).get()
  );
  const invBatch = aliceDb.batch();
  invSnap.docs.forEach((d) => invBatch.delete(d.ref));
  await assertSucceeds(invBatch.commit());

  const attSnap = await assertSucceeds(
    aliceDb.collection("events").doc("evt_del_solo").collection("attendees").get()
  );
  const attBatch = aliceDb.batch();
  attSnap.docs.forEach((d) => attBatch.delete(d.ref));
  await assertSucceeds(attBatch.commit());

  const cmtSnap = await assertSucceeds(
    aliceDb.collection("events").doc("evt_del_solo").collection("comments").get()
  );
  const cmtBatch = aliceDb.batch();
  cmtSnap.docs.forEach((d) => cmtBatch.delete(d.ref));
  await assertSucceeds(cmtBatch.commit());

  await assertSucceeds(aliceDb.collection("events").doc("evt_del_solo").delete());
});

test("7-day account deletion grace period blocks PENDING/PROCESSING client access, keeps deletion/outbox server-only, and restores normal access on RESTORED", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const past = new Date(Date.now() - 60_000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("users").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      username: "alice_gp",
      bio: "",
      postsCount: 0,
      friendsCount: 0,
      joinedEventsCount: 0,
      hostedEventsCount: 0,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("publicProfiles").doc(ALICE_UID).set({
      userId: ALICE_UID,
      displayName: "Alice",
      username: "alice_gp",
      bio: "",
      areaLabel: "SoMa",
      discoverable: true,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("publicProfiles").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      username: "bob_gp",
      bio: "",
      areaLabel: "SoMa",
      discoverable: true,
      createdAt: past,
      updatedAt: past,
    });
    await db.collection("accountDeletionRequests").doc(ALICE_UID).set({
      uid: ALICE_UID,
      status: "PENDING",
      scheduledDeletionAt: new Date(Date.now() + 7 * 24 * 60 * 60 * 1000),
    });
    await db.collection("emailOutbox").doc(`delreq_${ALICE_UID}_v1`).set({
      eventId: `delreq_${ALICE_UID}_v1`,
      uid: ALICE_UID,
      status: "PENDING",
    });
  });

  // Server-only collections strictly denied for clients
  await assertFails(aliceDb.collection("accountDeletionRequests").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("accountDeletionRequests").doc(ALICE_UID).update({ status: "RESTORED" }));
  await assertFails(aliceDb.collection("accountDeletionRequests").doc(ALICE_UID).delete());
  await assertFails(aliceDb.collection("emailOutbox").doc(`delreq_${ALICE_UID}_v1`).get());
  await assertFails(aliceDb.collection("emailOutbox").doc(`delreq_${ALICE_UID}_v1`).delete());

  // PENDING user denied read & write across protected collections
  await assertFails(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("users").doc(ALICE_UID).update({ bio: "blocked", updatedAt: past }));
  await assertFails(aliceDb.collection("publicProfiles").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("notifications").where("userId", "==", ALICE_UID).get());
  await assertFails(
    aliceDb.collection("reports").doc("rep_blocked").set({
      reporterId: ALICE_UID,
      targetType: "USER",
      targetId: BOB_UID,
      reason: "Test",
      status: "OPEN",
      createdAt: past,
    })
  );

  // Active unrelated user (Bob) remains completely unaffected
  await assertSucceeds(bobDb.collection("publicProfiles").doc(BOB_UID).get());

  // PROCESSING user also denied read & write
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("accountDeletionRequests").doc(ALICE_UID).update({ status: "PROCESSING" });
  });
  await assertFails(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertFails(aliceDb.collection("publicProfiles").doc(ALICE_UID).get());

  // RESTORED user immediately regains normal client access
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection("accountDeletionRequests").doc(ALICE_UID).update({ status: "RESTORED" });
  });
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).get());
  await assertSucceeds(aliceDb.collection("publicProfiles").doc(ALICE_UID).get());
});

