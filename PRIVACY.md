# Sreeb News privacy and network behavior

Sreeb News does not require an account. In-app search, choices, favorites and watch history stay on the device. The app requests internet access and network state, not GPS or contacts. Android cloud backup is disabled and the Android 12+ extraction rules exclude app data from the configured transfer paths.

- **News:** The app requests publicly available publisher feeds and Google News feeds. The Google News requests can include the city/country and topics chosen for the newscast. Artwork comes from publisher and logo hosts.
- **Video clips:** An official YouTube embed receives the selected video, ordinary connection information and the app's identity for embedding. YouTube controls availability, ads, captions and supported playback rates. A privacy-enhanced embed host is available; it does not make playback offline or anonymous.
- **Live TV:** The app reads the public iptv-org directory. When you select Live TV, it connects directly to the selected broadcaster's stream. HTTPS is preferred. Some streams use unencrypted HTTP and remain supported for compatibility.
- **Place and weather:** “Detect approximate city” is optional. If used, ipapi.co receives the device's public IP as part of the request and estimates its area. Weather uses Open-Meteo and sends the coordinates of a confirmed preset or compatible detected place. You can choose a preset without IP lookup. A typed place with no known coordinates is used for news without guessing its weather.

Provider information: [YouTube embedded player requirements](https://developers.google.com/youtube/terms/required-minimum-functionality), [iptv-org directory](https://github.com/iptv-org/api/), [ipapi.co privacy policy](https://ipapi.co/privacy/), [Open-Meteo terms](https://open-meteo.com/en/terms).
