import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;

/** JDK-only bootstrap for the official SDK archive; no curl/apt dependency. */
class Download {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("Usage: Download.java HTTPS_URL OUTPUT");
        URI uri = URI.create(args[0]);
        if (!"https".equals(uri.getScheme()) || !"dl.google.com".equals(uri.getHost())) {
            throw new IllegalArgumentException("Only the official HTTPS Android download host is allowed");
        }
        Path destination = Path.of(args[1]);
        try (HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NORMAL).build()) {
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    System.out.println("Downloading official Android SDK tools, attempt " + attempt);
                    HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(15)).GET().build();
                    HttpResponse<Path> response = client.send(request, HttpResponse.BodyHandlers.ofFile(
                            destination, StandardOpenOption.CREATE, StandardOpenOption.WRITE,
                            StandardOpenOption.TRUNCATE_EXISTING));
                    if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                    System.out.println("Downloaded " + Files.size(destination) + " bytes; SHA256 verification follows.");
                    return;
                } catch (IOException | InterruptedException failure) {
                    Files.deleteIfExists(destination);
                    if (failure instanceof InterruptedException || attempt == 3) throw failure;
                    System.err.println("Download attempt failed: " + failure.getMessage());
                    Thread.sleep(2000L * attempt);
                }
            }
        }
    }
}
