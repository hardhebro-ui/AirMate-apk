package com.example.data

import com.example.R
import com.example.models.ActivityCategory
import com.example.models.AppNotification
import com.example.models.CompanyActivity
import com.example.models.Conversation
import com.example.models.EventCategory
import com.example.models.EventMemory
import com.example.models.Friendship
import com.example.models.MediaType
import com.example.models.MeetingRequest
import com.example.models.SocialEvent
import com.example.models.SocialPost
import com.example.models.UserAvailability

/**
 * Clearly isolated SAMPLE DATA used strictly for Milestone 1 preview UX.
 * Every record sets `sampleData = true` and is visually labeled in the UI.
 * Never mixed into Firestore collections or presented as real available users.
 */
object SaathSampleData {

    const val DEFAULT_CENTER_LAT = 37.7749
    const val DEFAULT_CENTER_LNG = -122.4194

    val sampleEvents: List<SocialEvent> = listOf(
        SocialEvent(
            id = "sample_evt_coffee",
            hostId = "sample_host_1",
            hostName = "Maya Sharma (Sample)",
            title = "Golden Hour Rooftop Coffee",
            description = "Relaxed specialty coffee tasting and skyline chats. Bring a book, camera, or just good energy.",
            category = EventCategory.COFFEE.name,
            areaLabel = "SoMa Rooftop Terrace",
            coarseLat = 37.7795,
            coarseLng = -122.4125,
            visibility = "PUBLIC",
            attendeeCount = 14,
            maxAttendees = 24,
            scheduledLabel = "Sat • 5:30 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_rooftop,
            distanceKm = 0.8
        ),
        SocialEvent(
            id = "sample_evt_movie",
            hostId = "sample_host_2",
            hostName = "Kabir Patel (Sample)",
            title = "Park Indie Movie Night",
            description = "Blankets, fairy lights, and an open-air indie classic screening under the stars.",
            category = EventCategory.MOVIES.name,
            areaLabel = "Dolores Lawn Area",
            coarseLat = 37.7680,
            coarseLng = -122.4265,
            visibility = "PUBLIC",
            attendeeCount = 32,
            maxAttendees = 50,
            scheduledLabel = "Tonight • 7:45 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_cinema,
            distanceKm = 1.9
        ),
        SocialEvent(
            id = "sample_evt_party",
            hostId = "sample_host_3",
            hostName = "Rhea Kapoor (Sample)",
            title = "Twilight Vinyl Social",
            description = "Chill disco-house vinyl set, mocktails, and meeting new creatives across the city.",
            category = EventCategory.PARTY.name,
            areaLabel = "Arts Warehouse District",
            coarseLat = 37.7830,
            coarseLng = -122.4040,
            visibility = "PUBLIC",
            attendeeCount = 41,
            maxAttendees = 60,
            scheduledLabel = "Fri • 8:30 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_rooftop,
            distanceKm = 2.4
        ),
        SocialEvent(
            id = "sample_evt_food",
            hostId = "sample_host_4",
            hostName = "Dev Verma (Sample)",
            title = "Street Taco & Chai Crawl",
            description = "Sampling three neighborhood favorites ending with warm cardamom chai on the corner.",
            category = EventCategory.FOOD.name,
            areaLabel = "Mission Corridor",
            coarseLat = 37.7605,
            coarseLng = -122.4180,
            visibility = "PUBLIC",
            attendeeCount = 9,
            maxAttendees = 14,
            scheduledLabel = "Sun • 12:30 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_cafe,
            distanceKm = 2.8
        ),
        SocialEvent(
            id = "sample_evt_birthday",
            hostId = "sample_host_5",
            hostName = "Ananya Roy (Sample)",
            title = "Ananya's Picnic Birthday Jam",
            description = "Cake, acoustic guitar, board games, and sunset hangout near the waterfront.",
            category = EventCategory.BIRTHDAY.name,
            areaLabel = "Harbor Meadow",
            coarseLat = 37.7910,
            coarseLng = -122.4290,
            visibility = "PUBLIC",
            attendeeCount = 18,
            maxAttendees = 25,
            scheduledLabel = "Sun • 3:00 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_trail,
            distanceKm = 4.2
        ),
        SocialEvent(
            id = "sample_evt_gaming",
            hostId = "sample_host_6",
            hostName = "Neil Mehta (Sample)",
            title = "Co-op Board & Arcade Night",
            description = "Catan, Mario Kart bracket, and casual tabletop sessions. Beginners welcome!",
            category = EventCategory.GAMING.name,
            areaLabel = "Civic Center Lounge",
            coarseLat = 37.7775,
            coarseLng = -122.4240,
            visibility = "PUBLIC",
            attendeeCount = 11,
            maxAttendees = 16,
            scheduledLabel = "Thu • 6:30 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_rooftop,
            distanceKm = 1.4
        ),
        SocialEvent(
            id = "sample_evt_sports",
            hostId = "sample_host_7",
            hostName = "Zoya Khan (Sample)",
            title = "Sunrise Waterfront Run Club",
            description = "Easy 5K social pace along the bay followed by espresso stops.",
            category = EventCategory.SPORTS.name,
            areaLabel = "Embarcadero Promenade",
            coarseLat = 37.7955,
            coarseLng = -122.3935,
            visibility = "PUBLIC",
            attendeeCount = 22,
            maxAttendees = 40,
            scheduledLabel = "Sat • 7:30 AM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_trail,
            distanceKm = 6.1
        ),
        SocialEvent(
            id = "sample_evt_travel",
            hostId = "sample_host_8",
            hostName = "Aarav Joshi (Sample)",
            title = "Coastal Day-Trip Carpool",
            description = "Splitting gas for a scenic overlook hike, photo stops, and seaside lunch.",
            category = EventCategory.TRAVEL.name,
            areaLabel = "Golden Gate North",
            coarseLat = 37.8120,
            coarseLng = -122.4650,
            visibility = "PUBLIC",
            attendeeCount = 6,
            maxAttendees = 12,
            scheduledLabel = "Next Sat • 9:00 AM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_trail,
            distanceKm = 11.4
        ),
        SocialEvent(
            id = "sample_evt_music",
            hostId = "sample_host_9",
            hostName = "Tara Verma (Sample)",
            title = "Acoustic Sunset Jam",
            description = "Unplugged indie & jazz evening in the courtyard. Bring instruments or just listen.",
            category = EventCategory.MUSIC.name,
            areaLabel = "Garden Courtyard Stage",
            coarseLat = 37.7642,
            coarseLng = -122.4345,
            visibility = "PUBLIC",
            attendeeCount = 27,
            maxAttendees = 40,
            scheduledLabel = "Sat • 6:45 PM",
            sampleData = true,
            sampleBannerRes = R.drawable.img_sample_rooftop,
            distanceKm = 3.6
        )
    )

    val sampleActivities: List<CompanyActivity> = listOf(
        CompanyActivity(
            id = "sample_act_coffee",
            creatorId = "sample_u1",
            creatorName = "Tara (Sample)",
            title = "Coffee partner needed",
            description = "Checking out the new roastery on Valencia — would love company for an hour!",
            activityType = "Coffee partner needed",
            category = ActivityCategory.COFFEE.name,
            areaLabel = "Mid-Market Cafe Row",
            coarseLat = 37.7732,
            coarseLng = -122.4160,
            status = "OPEN",
            neededCount = 1,
            timeLabel = "Today • 4:00 PM",
            sampleData = true,
            distanceKm = 0.6
        ),
        CompanyActivity(
            id = "sample_act_movie",
            creatorId = "sample_u2",
            creatorName = "Rohan (Sample)",
            title = "Movie partner needed",
            description = "Have one extra ticket for the 7:15 PM sci-fi premiere downtown.",
            activityType = "Movie partner needed",
            category = ActivityCategory.MOVIES.name,
            areaLabel = "Metreon District",
            coarseLat = 37.7845,
            coarseLng = -122.4095,
            status = "OPEN",
            neededCount = 1,
            timeLabel = "Tonight • 7:15 PM",
            sampleData = true,
            distanceKm = 1.3
        ),
        CompanyActivity(
            id = "sample_act_dinner",
            creatorId = "sample_u3",
            creatorName = "Elena (Sample)",
            title = "Dinner companion",
            description = "Trying a new wood-fired ramen & izakaya bar — better with 2–3 foodies.",
            activityType = "Dinner companion",
            category = ActivityCategory.DINNER.name,
            areaLabel = "Hayes Valley",
            coarseLat = 37.7760,
            coarseLng = -122.4260,
            status = "OPEN",
            neededCount = 2,
            timeLabel = "Tonight • 8:00 PM",
            sampleData = true,
            distanceKm = 0.9
        ),
        CompanyActivity(
            id = "sample_act_walk",
            creatorId = "sample_u4",
            creatorName = "Sam (Sample)",
            title = "Walking partner",
            description = "Golden hour stroll by the waterfront pier, relaxed pace and photos.",
            activityType = "Walking partner",
            category = ActivityCategory.WALKING.name,
            areaLabel = "Bay Promenade",
            coarseLat = 37.7885,
            coarseLng = -122.3980,
            status = "OPEN",
            neededCount = 1,
            timeLabel = "Today • 6:00 PM",
            sampleData = true,
            distanceKm = 3.2
        ),
        CompanyActivity(
            id = "sample_act_gaming",
            creatorId = "sample_u5",
            creatorName = "Kian (Sample)",
            title = "Gaming partner",
            description = "Looking for a duo partner for retro arcade & table tennis at the club.",
            activityType = "Gaming partner",
            category = ActivityCategory.GAMING.name,
            areaLabel = "Lower Haight",
            coarseLat = 37.7712,
            coarseLng = -122.4320,
            status = "OPEN",
            neededCount = 1,
            timeLabel = "Tomorrow • 5:00 PM",
            sampleData = true,
            distanceKm = 1.8
        )
    )

    val sampleAvailablePeople: List<UserAvailability> = listOf(
        UserAvailability(
            userId = "sample_person_1",
            displayName = "Mira (Sample)",
            optedIn = true,
            areaLabel = "Downtown Area",
            coarseLat = 37.7768,
            coarseLng = -122.4150,
            mood = "Coffee",
            note = "Free for a quick latte chat near the square.",
            sampleData = true,
            sampleAvatarInitials = "MS",
            sampleAvatarColorHex = 0xFF008F81,
            distanceKm = 0.5
        ),
        UserAvailability(
            userId = "sample_person_2",
            displayName = "Arjun (Sample)",
            optedIn = true,
            areaLabel = "SoMa West",
            coarseLat = 37.7715,
            coarseLng = -122.4080,
            mood = "Walking",
            note = "Heading out for a sunset walk in 20 mins.",
            sampleData = true,
            sampleAvatarInitials = "AR",
            sampleAvatarColorHex = 0xFF3B82F6,
            distanceKm = 1.1
        ),
        UserAvailability(
            userId = "sample_person_3",
            displayName = "Sana (Sample)",
            optedIn = true,
            areaLabel = "Hayes Valley",
            coarseLat = 37.7790,
            coarseLng = -122.4295,
            mood = "Food",
            note = "Craving matcha or tacos — open to joining!",
            sampleData = true,
            sampleAvatarInitials = "SN",
            sampleAvatarColorHex = 0xFFFF6B57,
            distanceKm = 1.5
        ),
        UserAvailability(
            userId = "sample_person_4",
            displayName = "Leo (Sample)",
            optedIn = true,
            areaLabel = "Marina Edge",
            coarseLat = 37.7980,
            coarseLng = -122.4350,
            mood = "Movies",
            note = "Free after 7 PM for an indie screening.",
            sampleData = true,
            sampleAvatarInitials = "LV",
            sampleAvatarColorHex = 0xFF8B5CF6,
            distanceKm = 4.6
        )
    )

    val samplePublicPosts: List<SocialPost> = listOf(
        SocialPost(
            id = "sample_post_1",
            authorId = "sample_host_1",
            authorName = "Maya Sharma (Sample)",
            authorUsername = "maya_sample",
            caption = "Best golden hour hangout with new faces at the rooftop terrace. Next coffee social drops Saturday!",
            mediaType = MediaType.PHOTO.name,
            locationLabel = "SoMa Rooftop • Sample",
            visibility = "PUBLIC",
            likesCount = 128,
            commentsCount = 19,
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_rooftop,
            sampleTimeLabel = "2h ago",
            sampleAvatarColorHex = 0xFF008F81
        ),
        SocialPost(
            id = "sample_post_2",
            authorId = "sample_host_2",
            authorName = "Kabir Patel (Sample)",
            authorUsername = "kabir_sample",
            caption = "Outdoor cinema under the fairy lights never gets old. Who's bringing snacks next Friday?",
            mediaType = MediaType.VIDEO.name,
            locationLabel = "Dolores Lawn • Sample",
            visibility = "PUBLIC",
            likesCount = 246,
            commentsCount = 34,
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_cinema,
            sampleTimeLabel = "5h ago",
            sampleAvatarColorHex = 0xFF3B82F6
        ),
        SocialPost(
            id = "sample_post_3",
            authorId = "sample_host_4",
            authorName = "Dev Verma (Sample)",
            authorUsername = "dev_sample",
            caption = "Two lattes, warm croissants, and an hour of catching up. Morning coffee rituals hit different.",
            mediaType = MediaType.PHOTO.name,
            locationLabel = "Mission Roastery • Sample",
            visibility = "PUBLIC",
            likesCount = 94,
            commentsCount = 11,
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_cafe,
            sampleTimeLabel = "1d ago",
            sampleAvatarColorHex = 0xFFF59E0B
        ),
        SocialPost(
            id = "sample_post_4",
            authorId = "sample_host_7",
            authorName = "Zoya Khan (Sample)",
            authorUsername = "zoya_sample",
            caption = "Sunset loop along the waterfront trail was unreal today. Come join the Saturday run club!",
            mediaType = MediaType.PHOTO.name,
            locationLabel = "Bay Promenade • Sample",
            visibility = "PUBLIC",
            likesCount = 173,
            commentsCount = 22,
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_trail,
            sampleTimeLabel = "2d ago",
            sampleAvatarColorHex = 0xFFFF6B57
        )
    )

    val sampleMemories: List<EventMemory> = listOf(
        EventMemory(
            id = "sample_mem_1",
            eventId = "sample_evt_coffee",
            authorId = "sample_host_1",
            authorName = "Maya (Sample)",
            caption = "Golden Hour Coffee Crew",
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_rooftop,
            sampleEventTitle = "Rooftop Social"
        ),
        EventMemory(
            id = "sample_mem_2",
            eventId = "sample_evt_movie",
            authorId = "sample_host_2",
            authorName = "Kabir (Sample)",
            caption = "Park Cinema Magic",
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_cinema,
            sampleEventTitle = "Movie Night"
        ),
        EventMemory(
            id = "sample_mem_3",
            eventId = "sample_evt_travel",
            authorId = "sample_host_7",
            authorName = "Zoya (Sample)",
            caption = "Sunset Trail Walk",
            sampleData = true,
            sampleImageRes = R.drawable.img_sample_trail,
            sampleEventTitle = "Run Club"
        )
    )

    val sampleConversations: List<Conversation> = listOf(
        Conversation(
            id = "sample_conv_1",
            title = "Rooftop Coffee Group (Sample)",
            lastMessage = "Meet by the south terrace entrance at 5:30!",
            sampleData = true,
            sampleTimeLabel = "12m",
            sampleUnreadCount = 2
        ),
        Conversation(
            id = "sample_conv_2",
            title = "Movie Night Crew (Sample)",
            lastMessage = "Bringing extra picnic blankets and popcorn.",
            sampleData = true,
            sampleTimeLabel = "1h",
            sampleUnreadCount = 0
        )
    )

    val sampleMeetingRequests: List<MeetingRequest> = listOf(
        MeetingRequest(
            id = "sample_meet_1",
            title = "Coffee partner • Mid-Market",
            status = "PENDING",
            message = "Hi! Would love to join for a 4 PM latte if the spot is still open.",
            sampleData = true,
            sampleCounterpartName = "Tara (Sample)"
        )
    )

    val sampleFriendRequests: List<Friendship> = listOf(
        Friendship(
            id = "sample_fr_1",
            status = "PENDING",
            sampleData = true,
            sampleDisplayName = "Dev Verma (Sample)",
            sampleUsername = "dev_sample"
        )
    )

    val sampleNotifications: List<AppNotification> = listOf(
        AppNotification(
            id = "sample_notif_1",
            type = "EVENT",
            title = "Sample preview active",
            body = "Markers, feed posts, and inbox items marked SAMPLE are demo previews.",
            read = false,
            sampleData = true,
            sampleTimeLabel = "Now"
        ),
        AppNotification(
            id = "sample_notif_2",
            type = "MEETUP",
            title = "Park Indie Movie Night",
            body = "Sample event starting tonight at 7:45 PM near Dolores Lawn Area.",
            read = true,
            sampleData = true,
            sampleTimeLabel = "2h"
        )
    )
}
