import json
import os
import math

OUTPUT_DIR = "src/main/resources/Common/Resources/Models"

BASE_SPEED = 4
BASE_DURATION_AT_BASE_SPEED = 60
TRUE_BASE_DURATION = BASE_DURATION_AT_BASE_SPEED * BASE_SPEED  # 240
BASE_TIMES = [t * BASE_SPEED for t in [0, 8, 15, 23, 30, 38, 45, 53, 60]]

ROTATE_DELTAS = [
    {"x": 0, "y": 0, "z": 0, "w": 1},
    {"x": 0, "y": -0.38268, "z": 0, "w": 0.92388},
    {"x": 0, "y": -0.70711, "z": 0, "w": 0.70711},
    {"x": 0, "y": 0.92388, "z": 0, "w": -0.38268},
    {"x": 0, "y": -1, "z": 0, "w": 0},
    {"x": 0, "y": 0.92388, "z": 0, "w": 0.38268},
    {"x": 0, "y": 0.70711, "z": 0, "w": 0.70711},
    {"x": 0, "y": 0.38268, "z": 0, "w": 0.92388},
    {"x": 0, "y": 0, "z": 0, "w": -1}
]

COUNTER_ROTATE_DELTAS = [
    {"x": 0, "y": 0, "z": 0, "w": 1},
    {"x": 0, "y": 0.38268, "z": 0, "w": 0.92388},
    {"x": 0, "y": 0.70711, "z": 0, "w": 0.70711},
    {"x": 0, "y": 0.92388, "z": 0, "w": 0.38268},
    {"x": 0, "y": 1, "z": 0, "w": 0},
    {"x": 0, "y": 0.92388, "z": 0, "w": -0.38268},
    {"x": 0, "y": -0.70711, "z": 0, "w": 0.70711},
    {"x": 0, "y": -0.38268, "z": 0, "w": 0.92388},
    {"x": 0, "y": 0, "z": 0, "w": -1}
]

# TurningRight_VerticalNS (rotation around Z axis, North-South facing)
TURNING_RIGHT_VNS_TIMES = [t * BASE_SPEED for t in [0, 7, 15, 22, 30, 37, 45, 53, 60]]
TURNING_RIGHT_VNS_DELTAS = [
    {"x": 0.70711, "y": 0, "z": 0, "w": 0.70711},
    {"x": 0.66014, "y": -0.2534, "z": -0.2534, "w": 0.66014},
    {"x": 0.5, "y": -0.5, "z": -0.5, "w": 0.5},
    {"x": 0.28761, "y": -0.64597, "z": -0.64597, "w": 0.28761},
    {"x": 0, "y": -0.70711, "z": -0.70711, "w": 0},
    {"x": 0.2534, "y": 0.66014, "z": 0.66014, "w": 0.2534},
    {"x": 0.5, "y": 0.5, "z": 0.5, "w": 0.5},
    {"x": 0.66014, "y": 0.2534, "z": 0.2534, "w": 0.66014},
    {"x": -0.70711, "y": 0, "z": 0, "w": -0.70711}
]

# TurningLeft_VerticalNS
TURNING_LEFT_VNS_TIMES = [t * BASE_SPEED for t in [0, 7, 15, 22, 30, 38, 45, 52, 60]]
TURNING_LEFT_VNS_DELTAS = [
    {"x": 0.70711, "y": 0, "z": 0, "w": 0.70711},
    {"x": 0.66014, "y": 0.2534, "z": 0.2534, "w": 0.66014},
    {"x": 0.5, "y": 0.5, "z": 0.5, "w": 0.5},
    {"x": 0.28761, "y": 0.64597, "z": 0.64597, "w": 0.28761},
    {"x": 0, "y": 0.70711, "z": 0.70711, "w": 0},
    {"x": 0.28761, "y": -0.64597, "z": -0.64597, "w": 0.28761},
    {"x": 0.5, "y": -0.5, "z": -0.5, "w": 0.5},
    {"x": 0.64597, "y": -0.28761, "z": -0.28761, "w": 0.64597},
    {"x": -0.70711, "y": 0, "z": 0, "w": -0.70711}
]

# TurningRight_VerticalWE (rotation around X axis, West-East facing)
TURNING_RIGHT_VWE_TIMES = [t * BASE_SPEED for t in [0, 7, 15, 23, 30, 37, 45, 52, 60]]
TURNING_RIGHT_VWE_DELTAS = [
    {"x": 0, "y": 0, "z": -0.70711, "w": 0.70711},
    {"x": -0.2534, "y": -0.2534, "z": -0.66014, "w": 0.66014},
    {"x": -0.5, "y": -0.5, "z": -0.5, "w": 0.5},
    {"x": 0.66014, "y": 0.66014, "z": 0.2534, "w": -0.2534},
    {"x": -0.70711, "y": -0.70711, "z": 0, "w": 0},
    {"x": 0.66014, "y": 0.66014, "z": -0.2534, "w": 0.2534},
    {"x": 0.5, "y": 0.5, "z": -0.5, "w": 0.5},
    {"x": 0.28761, "y": 0.28761, "z": -0.64597, "w": 0.64597},
    {"x": 0, "y": 0, "z": 0.70711, "w": -0.70711}
]

# TurningLeft_VerticalWE
TURNING_LEFT_VWE_TIMES = [t * BASE_SPEED for t in [0, 7, 15, 23, 30, 38, 45, 53, 60]]
TURNING_LEFT_VWE_DELTAS = [
    {"x": 0, "y": 0, "z": -0.70711, "w": 0.70711},
    {"x": 0.2534, "y": 0.2534, "z": -0.66014, "w": 0.66014},
    {"x": 0.5, "y": 0.5, "z": -0.5, "w": 0.5},
    {"x": 0.6725, "y": 0.6725, "z": -0.21851, "w": 0.21851},
    {"x": 0.70711, "y": 0.70711, "z": 0, "w": 0},
    {"x": 0.64597, "y": 0.64597, "z": 0.28761, "w": -0.28761},
    {"x": -0.5, "y": -0.5, "z": -0.5, "w": 0.5},
    {"x": -0.2534, "y": -0.2534, "z": -0.66014, "w": 0.66014},
    {"x": 0, "y": 0, "z": 0.70711, "w": -0.70711}
]

SPEEDS = [1, 2, 4, 8, 16, 32]


def generate_animation(name, deltas, speed, base_times=None):
    if base_times is None:
        base_times = BASE_TIMES

    scaled_duration_raw = TRUE_BASE_DURATION / speed
    scaled_duration = round(scaled_duration_raw)
    if scaled_duration < 1:
        scaled_duration = 1

    # Build keyframes with scaled times
    keyframes = []
    seen_times = set()
    for i, (t, delta) in enumerate(zip(base_times, deltas)):
        scaled_time = round(t / speed)
        is_last = (i == len(base_times) - 1)

        if scaled_time in seen_times:
            if is_last:
                # Always keep the last keyframe: replace existing one at that time
                keyframes = [kf for kf in keyframes if kf["time"] != scaled_time]
            else:
                continue
        seen_times.add(scaled_time)
        keyframes.append({
            "time": scaled_time,
            "delta": delta,
            "interpolationType": "linear"
        })

    animation = {
        "formatVersion": 1,
        "duration": scaled_duration,
        "holdLastKeyframe": False,
        "nodeAnimations": {
            "movingpart": {
                "position": [],
                "orientation": keyframes,
                "shapeStretch": [],
                "shapeVisible": [],
                "shapeUvOffset": []
            }
        }
    }

    filename = f"{name}{speed}.blockyanim"
    filepath = os.path.join(OUTPUT_DIR, filename)
    with open(filepath, "w", newline="\n") as f:
        json.dump(animation, f, indent=2)
    print(f"Generated: {filepath} (duration={scaled_duration}, keyframes={len(keyframes)})")


if __name__ == "__main__":
    os.chdir(os.path.dirname(os.path.abspath(__file__)))
    os.makedirs(OUTPUT_DIR, exist_ok=True)

    animation_sets = [
        ("Rotate", ROTATE_DELTAS, None),
        ("CounterRotate", COUNTER_ROTATE_DELTAS, None),
        ("TurningRight_VerticalNS", TURNING_RIGHT_VNS_DELTAS, TURNING_RIGHT_VNS_TIMES),
        ("TurningLeft_VerticalNS", TURNING_LEFT_VNS_DELTAS, TURNING_LEFT_VNS_TIMES),
        ("TurningRight_VerticalWE", TURNING_RIGHT_VWE_DELTAS, TURNING_RIGHT_VWE_TIMES),
        ("TurningLeft_VerticalWE", TURNING_LEFT_VWE_DELTAS, TURNING_LEFT_VWE_TIMES),
    ]

    for speed in SPEEDS:
        for name, deltas, base_times in animation_sets:
            generate_animation(name, deltas, speed, base_times)

    total = len(SPEEDS) * len(animation_sets)
    print(f"\nDone! Generated {total} animation files.")
