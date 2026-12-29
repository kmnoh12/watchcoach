# Privacy policy

- Developer name __________
- Address __________
- Email watchcoach.dev@gmail.com
- Effective date __________

WatchCoach records and analyzes workouts without an account. It does not send workout records to a developer server.

## Workouts and profile

Your phone stores routines, workout dates and times, weights, reps, rest periods, analysis results, preferences and device and workout identifiers. Optional profile details include height, weight and measurement date, age, gender, body fat, skeletal muscle mass, goals, experience, limitations, equipment and watch placement. These help configure workouts and estimate calories. For cardio the app stores time, the starting speed, incline, intensity or watts you enter, calculated distance, average speed, average level and calories, and the average heart rate, steps and floors up and down measured by the watch. The watch uses wrist motion to estimate treadmill speed and stairmill level. Steps are counted on cardio workouts other than cycling if you allow the physical activity permission. On real stairs, the watch's barometer calculates floors up and down and step direction.

## Watch connection

Paired devices exchange plans, settings, progress, results, recent workout summaries (including weight) and device diagnostics through the Wear OS Data Layer in Google Play services. During workouts the watch measures motion and, with permission, heart rate. For strength workouts, it also sends per-set heart rate sensor event logs (BPM, timestamps, sensor status, workout phase, and sensor and app version info) alongside set sensor data.

The phone stores time-series heart rate records, raw sensor data and per-set heart rate event logs locally (such as in the `captures` folder) to count reps and analyze workouts. For older non-deleted cardio workouts without a saved heart rate graph, the phone may recover heart rate records on-device from an existing local cardio trace file (the Play Store build does not newly store or transfer cardio trace files). Pending transfers may remain on the watch until the phone confirms receipt. Without a Bluetooth connection, data may pass through Google servers over Wi-Fi or a mobile network. That transfer is end-to-end encrypted.

## Camera and diagnostics

When you count reps with the camera, MediaPipe analyzes poses on your device. This feature does not save video or send it to Google. MediaPipe sends usage and performance metrics to Google, including app name and version, device model, language, country, carrier country code and processing time. Google uses them to measure performance, troubleshoot and improve MediaPipe. Camera permission is also used when you take a workout result photo; photos you take or pick from your gallery are not sent externally unless you save or share them. The phone and watch log app errors, exits, device and memory info, camera initialization errors and heart rate sensor status summaries locally, without automatically sending them to a developer server.

## Backup and sharing

Depending on Android settings, workout history and preferences may be backed up automatically or transferred between devices. On the phone, raw time-series heart rate files, sensor files and per-set heart rate event logs (`captures`), device body profile files, cached live watch messages, error and exit diagnostics, and development or calibration files are excluded from automatic cloud backup. On Android 12 and higher, these exclusions apply only to cloud backup and such files may be included in direct device-to-device transfers; on Android 11 and lower, the same exclusions apply to both cloud backup and direct transfers. Automatic phone backup may include workout history and preferences as well as average and peak heart rate in set analysis, average cardio heart rate, steps and floors up and down, estimated calories, the weight and measurement date used for calorie estimates, and watch wearing placement settings. On the watch, only selected settings and personal motion patterns are included in automatic backup; pending sensor and heart rate files, active workout, heart rate and cardio state, and summaries containing weight are excluded from cloud backup.

Your manual ZIP backup includes workouts, time-series heart rate records, profile and settings, and excludes raw sensor files (including per-set heart rate event logs) and diagnostics. You choose where to save it, including cloud storage. The exported backup file is not encrypted. Anyone who has the file can read it. Saving or sharing result images or photos or copying text may leave copies in your gallery, selected app or clipboard.

## Retention and deletion

Local records remain until you delete them or clear app data. Deleting a workout also removes its time-series heart rate records, per-set heart rate event logs, heart rate values stored in set analysis and calorie estimates. When deleting a workout you can also choose to delete its raw sensor data; protected files linked to calibration or review may remain, while their heart rate event logs are deleted. Clear app data on each device and delete external copies and backups separately. Google handles and retains metrics under its privacy policy.
