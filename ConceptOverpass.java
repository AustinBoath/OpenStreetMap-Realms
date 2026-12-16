package realms;

import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.*;
import javax.net.ssl.SSLException;

/** Concept imports only. Never substitute real-world data for an OGF backup. */
final class ConceptOverpass {
    static final List<String> HOSTS=List.of("overpass-api.de","overpass.private.coffee");
    interface Endpoint { String read(String host,String query) throws IOException,InterruptedException; }

    static java.util.Map<ConceptImport.Key,ConceptImport.Item> fetch(String query) throws IOException,InterruptedException {
        return fetch(query,ConceptOverpass::request);
    }

    static java.util.Map<ConceptImport.Key,ConceptImport.Item> fetch(String query,Endpoint endpoint) throws IOException,InterruptedException {
        StringBuilder errors=new StringBuilder();
        for(String host:HOSTS){
            try {
                String data=endpoint.read(host,query);
                // Overpass can return HTML or partial JSON with HTTP 200.
                try { return ConceptImport.decode(data); }
                catch(RuntimeException invalid){ throw new IOException("incomplete response",invalid); }
            } catch(TerritoryBackup.TooLarge size){ throw size; }
            catch(IOException e){
                String reason=e.getMessage();
                if(e instanceof HttpTimeoutException || e instanceof SocketTimeoutException) reason="timed out";
                else if(e instanceof SSLException) reason="TLS certificate or connection failure";
                else if(e instanceof UnknownHostException) reason="DNS lookup failed";
                else if(e instanceof ConnectException) reason="connection failed";
                else if(reason==null || !reason.matches("HTTP [0-9]{3}|incomplete response|server error")) reason="network error";
                if(!errors.isEmpty())errors.append(" · ");
                errors.append(host).append(" (").append(reason).append(")");
            }
        }
        throw new Unavailable(errors.toString());
    }
    static final class Unavailable extends IOException {
        Unavailable(String message){super(message);}
    }

    private static String request(String host,String query) throws IOException,InterruptedException {
        String data=URLEncoder.encode("[out:json][timeout:90];"+query,StandardCharsets.UTF_8);
        var req=HttpRequest.newBuilder(URI.create("https://"+host+"/api/interpreter?data="+data))
            .version(HttpClient.Version.HTTP_1_1)
            .header("User-Agent","OpenStreetMap-Realms/1.4 (+https://github.com/AustinBoath/OpenStreetMap-Realms)")
            .header("Accept","application/json")
            .timeout(Duration.ofSeconds(105)).build();
        var response=TerritoryBackup.HTTP.send(req,HttpResponse.BodyHandlers.ofInputStream());
        try(var stream=response.body()){
            int code=response.statusCode();
            if(code==413 || code==414)throw new TerritoryBackup.TooLarge("request too large");
            if(code!=200)throw new IOException("HTTP "+code);
            // With ofInputStream the HTTP request timeout only covers response headers.
            int limit=16*1024*1024;
            var read=new FutureTask<byte[]>(()->stream.readNBytes(limit));
            Thread.startVirtualThread(read);
            byte[] bytes;
            try { bytes=read.get(45,TimeUnit.SECONDS); }
            catch(TimeoutException timeout){throw new HttpTimeoutException("body timed out");}
            catch(ExecutionException failure){throw new IOException("incomplete response",failure);}
            finally { read.cancel(true); }
            if(bytes.length==limit)throw new TerritoryBackup.TooLarge("response too large");
            String raw=new String(bytes,StandardCharsets.UTF_8);
            if(raw.contains("\"remark\"")){
                Object remark;
                try { remark=Json.parseObject(raw).get("remark"); }
                catch(RuntimeException bad){throw new IOException("incomplete response",bad);}
                if(remark!=null){
                    if(remark.toString().matches("(?is).*(timeout|timed out|memory|too large).*"))
                        throw new TerritoryBackup.TooLarge("query limit");
                    throw new IOException("server error");
                }
            }
            return raw;
        }
    }
}
