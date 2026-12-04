#!/usr/bin/env python3
"""Small Subsonic fixture for trying Egg Player with generated music and artwork."""

import argparse
from array import array
from datetime import datetime, timezone
import hashlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import io
import json
import math
import struct
import sys
from threading import Lock
from urllib.parse import parse_qs, urlsplit
import wave
import zlib


ARTISTS = [
    {"id": "artist-1", "name": "June Static", "coverArt": "a"},
    {"id": "artist-2", "name": "Glass Atlas", "coverArt": "b"},
    {"id": "artist-3", "name": "Mara Vale", "coverArt": "c"},
]
ALBUMS = {
    cover: {"id": cover, "name": title, "artist": artist["name"], "artistId": artist["id"],
            "coverArt": cover, "year": 2025, "genre": genre}
    for (cover, title, genre), artist in zip(
        [("a", "Soft Signal", "Electronic"), ("b", "Night Ferry", "Ambient"), ("c", "Quiet Hours", "Jazz")],
        ARTISTS,
    )
}
TRACKS = {
    str(index + 1): {
        "id": str(index + 1), "title": title, "album": album["name"], "albumId": album["id"],
        "artist": album["artist"], "artistId": album["artistId"], "coverArt": album["coverArt"],
        "duration": 38, "track": index % 2 + 1, "genre": album["genre"],
        "suffix": "wav", "bitRate": 256, "bitDepth": 16, "samplingRate": 16000, "channelCount": 1,
    }
    for index, title in enumerate(["Low Orbit", "Room Tone", "Harbor Lights", "Blue Passage", "Dawn Study", "Glasshouse"])
    for album in [ALBUMS["abc"[index // 2]]]
}


def tone(index):
    sample_rate = 16000
    notes = (130.81, 146.83, 164.81, 174.61, 196.00, 220.00)
    frequency = notes[index % len(notes)]
    samples = array("h")
    for sample in range(38 * sample_rate):
        time = sample / sample_rate
        envelope = min(time, 1, 38 - time) * (0.5 + 0.5 * math.sin(time * 1.7) ** 2)
        chord = sum(math.sin(2 * math.pi * frequency * factor * time) for factor in (1, 1.4983, 2))
        samples.append(int(1100 * envelope * chord))
    if sys.byteorder != "little":
        samples.byteswap()
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setparams((1, 2, sample_rate, 0, "NONE", "not compressed"))
        audio.writeframes(samples.tobytes())
    return buffer.getvalue()


def artwork(cover):
    width = 450
    colors = {
        "a": ((32, 24, 66), (242, 163, 103)),
        "b": ((14, 49, 62), (100, 206, 197)),
        "c": ((61, 24, 40), (222, 126, 180)),
    }
    base, accent = colors.get(cover, colors["a"])
    shift = list(colors).index(cover) if cover in colors else 0
    pixels = bytearray()
    for y in range(width):
        pixels.append(0)
        for x in range(width):
            u, v = x / width, y / width
            points = math.hypot(u - (0.45 + shift * 0.1), v - 0.43)
            wavelet = math.sin(points * (110 - shift * 17) + math.sin(u * 12) * 3)
            mask = max(0, min(1, (0.64 - points) * 3))
            dither = ((x * 253 + y * 197) % 29) / 700
            mix = max(0, min(1, (wavelet + 1) * 0.32 * mask + dither))
            pixels.extend(int(low + (high - low) * mix) for low, high in zip(base, accent))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, width, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(pixels)) + chunk(b"IEND", b""))


class Library:
    def __init__(self):
        self.stars = set()
        self.ratings = {}
        self.plays = {"1": 11, "3": 5, "6": 2}
        self.played = {"1": "2026-10-08T09:15:00Z", "3": "2026-10-10T19:20:00Z", "6": "2026-10-06T12:00:00Z"}
        self.playlists = {"p1": {"name": "After Hours", "songs": ["2", "3", "6"]}}
        self.next_id = 2

    def decorate(self, item):
        identifier = item["id"]
        result = dict(item)
        if identifier in TRACKS:
            result["playCount"] = self.plays.get(identifier, 0)
            result["userRating"] = self.ratings.get(identifier, 0)
            if identifier in self.played:
                result["played"] = self.played[identifier]
        if identifier in ALBUMS:
            songs = [key for key, song in TRACKS.items() if song["albumId"] == identifier]
            result["playCount"] = sum(self.plays.get(key, 0) for key in songs)
            last = max((self.played.get(key, "") for key in songs), default="")
            if last:
                result["played"] = last
        if identifier in self.stars:
            result["starred"] = "2025-01-01T00:00:00Z"
        return result

    def playlist(self, id):
        value = self.playlists[id]
        songs = value["songs"]
        return {"id": id, "name": value["name"], "owner": "demo", "songCount": len(songs),
                "coverArt": TRACKS[songs[0]]["coverArt"] if songs else None}

    def dispatch(self, endpoint, params):
        def param(key, default=""):
            return params.get(key, [default])[0]

        def matching(items, words):
            return [self.decorate(item) for item in items if words in " ".join(map(str, item.values())).lower()]

        def page(values, offset, size):
            start = int(param(offset, "0"))
            return values[start:start + int(param(size, "50"))]

        id = param("id")
        if endpoint == "getAlbumList2":
            albums = list(ALBUMS.values())
            if param("type") in ("recent", "frequent"):
                rank = "played" if param("type") == "recent" else "playCount"
                ranked = [self.decorate(album) for album in albums]
                albums = sorted((album for album in ranked if album.get(rank)),
                                key=lambda item: item[rank], reverse=True)
            elif param("type") == "byGenre":
                albums = [album for album in albums if album["genre"] == param("genre")]
            elif param("type") == "alphabeticalByName":
                albums = sorted(albums, key=lambda item: item["name"])
            elif param("type") == "alphabeticalByArtist":
                albums = sorted(albums, key=lambda item: item["artist"])
            return {"albumList2": {"album": page(matching(albums, ""), "offset", "size")}}
        if endpoint == "getAlbum":
            songs = [self.decorate(track) for track in TRACKS.values() if track["albumId"] == id]
            return {"album": dict(self.decorate(ALBUMS[id]), song=songs)}
        if endpoint == "getArtists":
            return {"artists": {"index": [{"artist": matching(ARTISTS, "")}]}}
        if endpoint == "getArtist":
            artist = next(item for item in ARTISTS if item["id"] == id)
            albums = [self.decorate(album) for album in ALBUMS.values() if album["artistId"] == id]
            return {"artist": dict(self.decorate(artist), album=albums)}
        if endpoint == "getGenres":
            return {"genres": {"genre": [{"value": album["genre"]} for album in ALBUMS.values()]}}
        if endpoint == "getSong":
            return {"song": self.decorate(TRACKS[id])}
        if endpoint == "getRandomSongs":
            songs = [song for song in TRACKS.values() if not param("genre") or song["genre"] == param("genre")]
            return {"randomSongs": {"song": matching(reversed(songs), "")}}
        if endpoint == "getSonicSimilarTracks":
            songs = [self.decorate(track) for track in TRACKS.values() if track["id"] != id]
            return {"sonicMatch": [{"entry": song, "similarity": 0.8} for song in songs[:int(param("count", "10"))]]}
        if endpoint == "search3":
            query = param("query").lower()
            return {"searchResult3": {
                kind: page(matching(items, query), f"{kind}Offset", f"{kind}Count")
                for kind, items in (("song", TRACKS.values()), ("album", ALBUMS.values()), ("artist", ARTISTS))
            }}
        if endpoint == "getStarred2":
            return {"starred2": {
                kind: [self.decorate(item) for item in items if item["id"] in self.stars]
                for kind, items in (("song", TRACKS.values()), ("album", ALBUMS.values()), ("artist", ARTISTS))
            }}
        if endpoint in ("star", "unstar"):
            for key in ("id", "albumId", "artistId"):
                for value in params.get(key, []):
                    (self.stars.add if endpoint == "star" else self.stars.discard)(value)
        elif endpoint == "setRating":
            self.ratings[id] = int(param("rating"))
        elif endpoint == "getPlaylists":
            return {"playlists": {"playlist": [self.playlist(key) for key in self.playlists]}}
        elif endpoint == "getPlaylist":
            return {"playlist": dict(self.playlist(id), entry=[self.decorate(TRACKS[key])
                                                               for key in self.playlists[id]["songs"]])}
        elif endpoint == "createPlaylist":
            key = f"p{self.next_id}"
            self.next_id += 1
            self.playlists[key] = {"name": param("name"), "songs": params.get("songId", [])}
            return {"playlist": self.playlist(key)}
        elif endpoint == "updatePlaylist":
            value = self.playlists[param("playlistId")]
            for index in sorted(map(int, params.get("songIndexToRemove", [])), reverse=True):
                value["songs"].pop(index)
            value["songs"].extend(params.get("songIdToAdd", []))
            value["name"] = param("name", value["name"])
        elif endpoint == "deletePlaylist":
            del self.playlists[id]
        elif endpoint == "scrobble" and param("submission") == "true":
            self.plays[id] = self.plays.get(id, 0) + 1
            self.played[id] = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        elif endpoint == "getLyricsBySongId":
            return {"lyricsList": {"structuredLyrics": [{"synced": True, "line": [
                {"start": 0, "value": "A little light against the morning"},
                {"start": 9000, "value": "And miles of quiet in between"},
                {"start": 19000, "value": "The city keeps its windows open"},
                {"start": 28500, "value": "Until the last train leaves the scene"},
            ]}]}}
        return {}


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, _, *args):
        pass

    def do_POST(self):
        self.handle_endpoint(self.rfile.read(int(self.headers.get("Content-Length", "0"))).decode())

    def do_GET(self):
        self.handle_endpoint("")

    def handle_endpoint(self, body):
        parsed = urlsplit(self.path)
        params = {**parse_qs(parsed.query), **parse_qs(body)}
        endpoint = parsed.path.rsplit("/", 1)[-1].removesuffix(".view")
        salt = params.get("s", [""])[0]
        expected = hashlib.md5(("eggplayer" + salt).encode()).hexdigest()
        if params.get("u") != ["demo"] or params.get("t") != [expected] or not salt:
            return self.reply({"status": "failed", "error": {"code": 40, "message": "Invalid credentials."}})
        id = params.get("id", [""])[0]
        if endpoint in ("stream", "download") and id in self.server.audio:
            return self.send_bytes(self.server.audio[id], "audio/wav", allow_range=True)
        if endpoint == "getCoverArt" and id in self.server.covers:
            return self.send_bytes(self.server.covers[id], "image/png")
        try:
            with self.server.library_lock:
                response = self.server.library.dispatch(endpoint, params)
            self.reply({"status": "ok", **response})
        except (KeyError, IndexError, ValueError, StopIteration):
            self.reply({"status": "failed", "error": {"code": 70, "message": "Music item not found."}})

    def reply(self, response):
        body = json.dumps({"subsonic-response": {"version": "1.16.1", **response}}).encode()
        self.send_bytes(body, "application/json")

    def send_bytes(self, data, mime, allow_range=False):
        match = self.headers.get("Range", "").removeprefix("bytes=").split("-", 1)
        start, end = 0, len(data) - 1
        partial = allow_range and len(match) == 2 and match[0].isdigit()
        if partial:
            start = int(match[0])
            end = min(end, int(match[1])) if match[1].isdigit() else end
            if start > end:
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{len(data)}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
        self.send_response(206 if partial else 200)
        if allow_range:
            self.send_header("Accept-Ranges", "bytes")
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{len(data)}")
        self.send_header("Content-Type", mime)
        self.send_header("Content-Length", str(end - start + 1))
        self.end_headers()
        self.wfile.write(data[start:end + 1])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8765)
    args = parser.parse_args()
    with ThreadingHTTPServer((args.host, args.port), Handler) as server:
        server.library = Library()
        server.library_lock = Lock()
        server.audio = {id: tone(index) for index, id in enumerate(TRACKS)}
        server.covers = {id: artwork(id) for id in ALBUMS}
        print(f"Egg Player fixture on http://{args.host}:{args.port}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
